package com.inverseek.cluster;

import java.net.URI;
import java.nio.file.*;
import java.util.*;

public record ClusterConfig(URI consulUrl,String namespace,Map<String,URI> holders,String placement,int taskThreads,int pollMs,int repairSeconds,String tokenEnvironment) {
    public static ClusterConfig load(Path file) throws Exception {
        Properties p=new Properties(); try(var r=Files.newBufferedReader(file)) { p.load(r); }
        Set<String> keys=Set.of("consul.url","consul.token-env","namespace","holders","placement","tasks.threads","tasks.poll-ms","replication.repair-seconds");
        for(String key:p.stringPropertyNames()) if(!keys.contains(key)) throw new IllegalArgumentException("Unknown cluster property: "+key);
        Map<String,URI> holders=new TreeMap<>();
        for(String holder:p.getProperty("holders","").split(",")) {
            String[] parts=holder.strip().split("=",2);
            if(parts.length!=2 || !parts[0].matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}") || holders.put(parts[0],http(parts[1]))!=null) throw new IllegalArgumentException("Invalid/duplicate holder");
        }
        return new ClusterConfig(http(p.getProperty("consul.url","http://127.0.0.1:8500")),p.getProperty("namespace","inverseek/lab"),holders,
                p.getProperty("placement","physical"),Integer.parseInt(p.getProperty("tasks.threads","4")),Integer.parseInt(p.getProperty("tasks.poll-ms","1000")),
                Integer.parseInt(p.getProperty("replication.repair-seconds","30")),p.getProperty("consul.token-env","CONSUL_HTTP_TOKEN"));
    }
    public ClusterConfig {
        holders=Map.copyOf(holders);
        if(holders.size()<2 || new HashSet<>(holders.values()).size()!=holders.size()) throw new IllegalArgumentException("At least two distinct holder endpoints are required");
        if(!Set.of("physical","process-simulation").contains(placement) || taskThreads<1 || taskThreads>32 || pollMs<100 || pollMs>60000 || repairSeconds<5)
            throw new IllegalArgumentException("Invalid cluster budgets/placement");
        if(!tokenEnvironment.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("Invalid token environment name");
        TaskCoordinator.validateNamespace(namespace);
    }
    private static URI http(String value) {
        URI uri=URI.create(value.strip());
        if(!Set.of("http","https").contains(uri.getScheme()) || uri.getHost()==null || uri.getPort()<1 || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null || !(uri.getPath().isEmpty() || uri.getPath().equals("/")))
            throw new IllegalArgumentException("Expected HTTP(S) endpoint with explicit port and no path/credentials/query");
        return uri;
    }
}
