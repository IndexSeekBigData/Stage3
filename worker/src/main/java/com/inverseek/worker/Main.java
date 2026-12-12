package com.inverseek.worker;

import com.google.gson.GsonBuilder;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

public final class Main {
    private Main() { }
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !(args[0].equals("--config") || args[0].equals("--check-config")))
            throw new IllegalArgumentException("Usage: java -jar inverseek-worker.jar --config|--check-config node.properties");
        NodeConfig config = NodeConfig.load(Path.of(args[1]));
        if (args[0].equals("--check-config")) {
            if(config.clusterConfigFile()!=null) com.inverseek.cluster.ClusterConfig.load(config.clusterConfigFile());
            System.out.println(new GsonBuilder().setPrettyPrinting().create().toJson(config.properties())); return;
        }
        WorkerRuntime worker = new WorkerRuntime(config);
        Runtime.getRuntime().addShutdownHook(new Thread(worker::close, "worker-shutdown"));
        worker.start();
        new CountDownLatch(1).await();
    }
}
