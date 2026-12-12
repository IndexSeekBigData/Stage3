package com.inverseek.worker;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** Host/worker configuration. Relative storage paths are relative to the file. */
public record NodeConfig(String hostId, String workerId, String bindHost, String advertiseHost,
                         Set<Role> roles, Path dataDirectory, URI sourceBaseUrl, int adminPort,
                         Map<Role,Integer> ports, Map<Role,Integer> threads, int adminThreads, Path clusterConfigFile) {
    private static final Set<String> KEYS = Set.of("config.version", "host.id", "worker.id", "bind.host", "advertise.host", "roles",
            "paths.data", "source.base-url", "ports.admin", "ports.ingestion", "ports.indexing", "ports.search",
            "threads.admin", "threads.ingestion", "threads.indexing", "threads.search", "cluster.config");

    public NodeConfig {
        require(hostId != null && hostId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"), "Invalid host.id");
        require(workerId != null && workerId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}"), "Invalid worker.id");
        require(bindHost != null && !bindHost.isBlank(), "bind.host is required");
        require(advertiseHost != null && !Set.of("0.0.0.0", "::", "[::]").contains(advertiseHost), "advertise.host must be reachable, not a wildcard");
        endpoint(advertiseHost, 1);
        require(!roles.isEmpty(), "Assign at least one role");
        roles = Collections.unmodifiableSet(EnumSet.copyOf(roles));
        ports = Map.copyOf(ports); threads = Map.copyOf(threads);
        dataDirectory = dataDirectory.toAbsolutePath().normalize();
        require(dataDirectory.getParent() != null, "Do not use a drive/filesystem root as paths.data");
        require(Set.of("http", "https").contains(sourceBaseUrl.getScheme()) && sourceBaseUrl.getHost() != null
                && sourceBaseUrl.getUserInfo() == null && sourceBaseUrl.getQuery() == null && sourceBaseUrl.getFragment() == null,
                "source.base-url must be an absolute HTTP(S) base without credentials/query/fragment");
        require(adminPort >= 0 && adminPort <= 65535, "Invalid ports.admin");
        require(adminThreads >= 8 && adminThreads <= 1024, "threads.admin must be 8..1024");
        Set<Integer> assigned = new HashSet<>(); if (adminPort != 0) assigned.add(adminPort);
        for (Role role : Role.values()) {
            require(ports.containsKey(role) && threads.containsKey(role), "Missing role port/thread budget");
            int port = ports.get(role), count = threads.get(role);
            require(port >= 0 && port <= 65535, "Invalid port for " + role.label());
            require(count >= 8 && count <= 1024, "HTTP threads must be 8..1024 for " + role.label());
            if (roles.contains(role) && port != 0) require(assigned.add(port), "Selected roles/admin cannot share a port");
        }
    }

    private static void require(boolean valid, String message) { if (!valid) throw new IllegalArgumentException(message); }

    public static NodeConfig load(Path file) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) { properties.load(reader); }
        return from(properties, file.toAbsolutePath().normalize().getParent());
    }

    static NodeConfig from(Properties properties, Path base) {
        for (String key : properties.stringPropertyNames()) require(KEYS.contains(key), "Unknown node property: " + key);
        require(value(properties, "config.version", "1").equals("1"), "Unsupported config.version");
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (String role : value(properties, "roles", "").split(",", -1)) {
            require(!role.isBlank(), "roles must contain known, nonempty role names");
            try { require(roles.add(Role.parse(role)), "Duplicate role: " + role); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("Invalid roles: " + properties.getProperty("roles"), e); }
        }
        Map<Role,Integer> ports = new EnumMap<>(Role.class), threads = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            ports.put(role, number(properties, "ports." + role.label(), 7001 + role.ordinal()));
            threads.put(role, number(properties, "threads." + role.label(), 16));
        }
        String workerId = value(properties, "worker.id", "");
        Path data = Path.of(value(properties, "paths.data", "data/" + workerId));
        if (!data.isAbsolute()) data = base.resolve(data);
        String clusterFile = value(properties,"cluster.config","");
        Path cluster = clusterFile.isEmpty() ? null : base.resolve(clusterFile).toAbsolutePath().normalize();
        String source = value(properties, "source.base-url", "http://127.0.0.1:8090").replaceAll("/+$", "");
        return new NodeConfig(value(properties, "host.id", ""), workerId, value(properties, "bind.host", "127.0.0.1"),
                value(properties, "advertise.host", "127.0.0.1"), roles, data, URI.create(source),
                number(properties, "ports.admin", 7100), ports, threads, number(properties, "threads.admin", 16), cluster);
    }

    private static String value(Properties p, String key, String fallback) { return p.getProperty(key, fallback).strip(); }
    private static int number(Properties p, String key, int fallback) { return Integer.parseInt(value(p, key, Integer.toString(fallback))); }

    public static String endpoint(String host, int port) {
        try {
            URI uri = new URI("http", null, host, port, null, null, null);
            require(uri.getHost() != null, "Invalid advertise.host"); return uri.toASCIIString();
        } catch (java.net.URISyntaxException e) { throw new IllegalArgumentException("Invalid advertise.host", e); }
    }

    /** Canonical values for a launcher snapshot; no classpath role defaults. */
    public Map<String,String> properties() {
        Map<String,String> result = new TreeMap<>();
        result.put("config.version", "1"); result.put("host.id", hostId); result.put("worker.id", workerId);
        result.put("bind.host", bindHost); result.put("advertise.host", advertiseHost);
        result.put("roles", roles.stream().map(Role::label).sorted().reduce((a,b) -> a + "," + b).orElseThrow());
        result.put("paths.data", dataDirectory.toString().replace('\\', '/')); result.put("source.base-url", sourceBaseUrl.toString());
        result.put("ports.admin", Integer.toString(adminPort)); result.put("threads.admin", Integer.toString(adminThreads));
        if(clusterConfigFile!=null) result.put("cluster.config",clusterConfigFile.toString().replace('\\','/'));
        for (Role role : Role.values()) {
            result.put("ports." + role.label(), ports.get(role).toString());
            result.put("threads." + role.label(), threads.get(role).toString());
        }
        return Collections.unmodifiableMap(result);
    }
}
