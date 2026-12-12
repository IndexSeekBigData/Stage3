package com.inverseek.worker;

import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

public record RuntimeIdentity(String instanceId, long pid, String machineHostname, String startedAt, String artifactSha256) {
    static RuntimeIdentity create() {
        String hostname = System.getenv("COMPUTERNAME");
        if (hostname == null || hostname.isBlank()) {
            try { hostname = java.net.InetAddress.getLocalHost().getHostName(); }
            catch (Exception e) { hostname = "unknown"; }
        }
        String hash = null;
        try {
            Path location = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(location)) {
                var digest = MessageDigest.getInstance("SHA-256");
                try (var input = Files.newInputStream(location)) {
                    byte[] buffer = new byte[65536]; int count;
                    while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
                }
                hash = HexFormat.of().formatHex(digest.digest());
            }
        } catch (Exception e) { throw new IllegalStateException("Cannot identify worker artifact", e); }
        return new RuntimeIdentity(UUID.randomUUID().toString(), ProcessHandle.current().pid(), hostname, Instant.now().toString(), hash);
    }

    public String roleInstance(String role) { return instanceId + "/" + role; }
}
