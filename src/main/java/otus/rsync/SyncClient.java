package otus.rsync;

import java.io.*;
import java.net.*;
import java.util.*;

public class SyncClient {
    private final String serverHost;
    private final int serverPort;

    public SyncClient(String serverHost, int serverPort) {
        if (serverHost == null || serverHost.trim().isEmpty()) {
            throw new IllegalArgumentException("Server host cannot be null or empty");
        }
        if (serverPort < 1 || serverPort > 65535) {
            throw new IllegalArgumentException("Port must be between 1 and 65535");
        }
        this.serverHost = serverHost;
        this.serverPort = serverPort;
    }

    public void syncWithServer(String localPath, String remotePath, Config config) throws IOException {
        if (localPath == null || remotePath == null || config == null) {
            throw new IllegalArgumentException("Arguments cannot be null");
        }
        try (Socket socket = new Socket(serverHost, serverPort);
             ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
             ObjectInputStream ois = new ObjectInputStream(socket.getInputStream())) {
            socket.setSoTimeout(30000);
            oos.writeObject("LIST");
            oos.writeObject(remotePath);
            oos.flush();
            String response = (String) ois.readObject();
            if (!"OK".equals(response)) {
                throw new IOException("Server error: " + response);
            }
            @SuppressWarnings("unchecked")
            List<String> remoteFiles = (List<String>) ois.readObject();
            if (remoteFiles == null) {
                remoteFiles = new ArrayList<>();
            }
            if (config.isVerbose()) {
                System.out.println("Found " + remoteFiles.size() + " files on server");
            }
            File localDir = new File(localPath);
            if (!localDir.exists()) {
                boolean created = localDir.mkdirs();
                if (!created && config.isVerbose()) {
                    System.err.println("Could not create local directory: " + localPath);
                }
            }
            int successCount = 0;
            int errorCount = 0;
            for (String remoteFile : remoteFiles) {
                try {
                    if (config.isVerbose()) {
                        System.out.println("Downloading: " + remoteFile);
                    }
                    syncFile(remoteFile, localPath, remotePath, config);
                    successCount++;
                } catch (IOException e) {
                    if (config.isVerbose()) {
                        System.err.println("Failed to sync " + remoteFile + ": " + e.getMessage());
                    }
                    errorCount++;
                }
            }
            if (config.isVerbose()) {
                System.out.println("Sync complete: " + successCount + " successful, " +
                        errorCount + " failed");
            }
        } catch (SocketTimeoutException e) {
            throw new IOException("Connection timeout: " + e.getMessage());
        } catch (ClassNotFoundException e) {
            throw new IOException("Protocol error", e);
        } catch (ConnectException e) {
            throw new IOException("Cannot connect to server " + serverHost + ":" + serverPort, e);
        }
    }

    private void syncFile(String remoteFilePath, String localBasePath, String baseRemotePath, Config config) throws IOException {
        File localFile = new File(localBasePath, remoteFilePath);
        try (Socket socket = new Socket(serverHost, serverPort);
             ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
             ObjectInputStream ois = new ObjectInputStream(socket.getInputStream())) {
            socket.setSoTimeout(30000);
            boolean fileExists = localFile.exists() && localFile.isFile();
            if (fileExists && config.isChecksum()) {
                syncFileWithDelta(localFile, remoteFilePath, baseRemotePath, oos, ois, config);
            } else {
                syncFileFull(localFile, remoteFilePath, baseRemotePath, oos, ois, config);
            }
            if (config.isVerbose()) {
                System.out.println("Downloaded: " + remoteFilePath + " (" + localFile.length() + " bytes)");
            }
        } catch (ClassNotFoundException e) {
            throw new IOException("Protocol error", e);
        } catch (SocketTimeoutException e) {
            throw new IOException("Download timeout for: " + remoteFilePath);
        }
    }

    private void syncFileFull(File localFile, String remoteFilePath, String baseRemotePath, ObjectOutputStream oos, ObjectInputStream ois, Config config) throws IOException, ClassNotFoundException {
        oos.writeObject("SYNC");
        String fullRemotePath = buildRemotePath(remoteFilePath, baseRemotePath);
        oos.writeObject(fullRemotePath);
        oos.flush();
        String response = (String) ois.readObject();
        if (!"OK".equals(response)) {
            throw new IOException("Server error: " + response);
        }
        long fileSize = ois.readLong();
        FileUtils.createParentDirectories(localFile);
        downloadFileFull(localFile, ois, fileSize, config);
    }

    private void syncFileWithDelta(File localFile, String remoteFilePath, String baseRemotePath, ObjectOutputStream oos, ObjectInputStream ois, Config config) throws IOException, ClassNotFoundException {
        oos.writeObject("SIGNATURE");
        String fullRemotePath = buildRemotePath(remoteFilePath, baseRemotePath);
        oos.writeObject(fullRemotePath);
        oos.writeInt(config.getBlockSize());
        oos.flush();
        String response = (String) ois.readObject();
        if (!"OK".equals(response)) {
            syncFileFull(localFile, remoteFilePath, baseRemotePath, oos, ois, config);
            return;
        }
        @SuppressWarnings("unchecked")
        Map<Integer, Long> remoteSignature = (Map<Integer, Long>) ois.readObject();
        if (remoteSignature == null) {
            remoteSignature = new HashMap<>();
        }
        Map<Integer, Long> localSignature = FileComparator.generateFileSignature(localFile, config.getBlockSize());
        List<Integer> differentBlocks = new ArrayList<>();
        for (Map.Entry<Integer, Long> entry : remoteSignature.entrySet()) {
            int blockIndex = entry.getKey();
            Long remoteChecksum = entry.getValue();
            Long localChecksum = localSignature.get(blockIndex);
            if (localChecksum == null || !localChecksum.equals(remoteChecksum)) {
                differentBlocks.add(blockIndex);
            }
        }
        for (Integer blockIndex : localSignature.keySet()) {
            if (!remoteSignature.containsKey(blockIndex)) {
                differentBlocks.add(blockIndex);
            }
        }
        if (differentBlocks.isEmpty()) {
            if (config.isVerbose()) {
                System.out.println("File is up to date: " + remoteFilePath);
            }
            return;
        }
        oos.writeObject("DELTA");
        oos.writeObject(fullRemotePath);
        oos.writeObject(differentBlocks);
        oos.writeInt(config.getBlockSize());
        oos.flush();
        response = (String) ois.readObject();
        if (!"OK".equals(response)) {
            throw new IOException("Server delta error: " + response);
        }
        @SuppressWarnings("unchecked")
        List<DeltaGenerator.DeltaBlock> delta = (List<DeltaGenerator.DeltaBlock>) ois.readObject();
        DeltaGenerator.applyDelta(localFile, delta, config.getBlockSize());
        if (config.isVerbose()) {
            System.out.println("Delta applied: " + differentBlocks.size() + " blocks updated for " + remoteFilePath);
        }
    }

    private String buildRemotePath(String remoteFilePath, String baseRemotePath) {
        if (baseRemotePath == null || baseRemotePath.isEmpty() || baseRemotePath.equals("/")) {
            return remoteFilePath;
        }
        StringBuilder pathBuilder = new StringBuilder();
        if (baseRemotePath.startsWith("/")) {
            baseRemotePath = baseRemotePath.substring(1);
        }
        if (baseRemotePath.endsWith("/")) {
            baseRemotePath = baseRemotePath.substring(0, baseRemotePath.length() - 1);
        }
        pathBuilder.append(baseRemotePath).append("/").append(remoteFilePath);
        return pathBuilder.toString();
    }

    private void downloadFileFull(File localFile, ObjectInputStream ois, long fileSize, Config config) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(localFile);
             BufferedOutputStream bos = new BufferedOutputStream(fos)) {
            byte[] buffer = new byte[8192];
            long totalReceived = 0;
            int bytesRead;
            while (totalReceived < fileSize) {
                int maxToRead = (int) Math.min(buffer.length, fileSize - totalReceived);
                bytesRead = ois.read(buffer, 0, maxToRead);
                if (bytesRead == -1) {
                    throw new EOFException("Aborted. Received " +
                            totalReceived + " of " + fileSize + " bytes");
                }
                bos.write(buffer, 0, bytesRead);
                totalReceived += bytesRead;
                if (config.isVerbose()) {
                    int progress = (int) ((totalReceived * 100) / fileSize);
                    if (progress % 10 == 0 || totalReceived == fileSize) {
                        System.out.printf("\r  Progress: %d%%", progress);
                    }
                }
            }
            if (config.isVerbose()) {
                System.out.println();
            }
        }
    }

    public static void main(String[] args) {
        if (args.length < 2) {
            printUsage();
            return;
        }
        String source = args[0];
        String destination = args[1];
        if (source == null || destination == null) {
            System.err.println("Source and destination cannot be null");
            printUsage();
            return;
        }
        Config config = new Config(source, destination);
        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "-r":
                    config.setRecursive(true);
                    break;
                case "-v":
                    config.setVerbose(true);
                    break;
                case "--delete":
                    config.setDelete(true);
                    break;
                case "--no-checksum":
                    config.setChecksum(false);
                    break;
                case "--dry-run":
                    config.setDryRun(true);
                    config.setVerbose(true);
                    break;
                case "-h":
                case "--help":
                    printUsage();
                    return;
                default:
                    System.err.println("Unknown option: " + args[i]);
                    printUsage();
                    return;
            }
        }
        System.out.println("Directory Synchronization Tool");
        System.out.println("==============================");
        long startTime = System.currentTimeMillis();
        try {
            if (destination.startsWith("rsync://")) {
                handleRemoteSync(destination, source, config);
            } else {
                handleLocalSync(source, destination, config);
            }
        } catch (Exception e) {
            System.err.println("Sync failed: " + e.getMessage());
            logVerboseException(e, config);
        }
        long endTime = System.currentTimeMillis();
        long duration = endTime - startTime;
        System.out.println("\nOperation completed in " + duration + "ms");
    }

    private static void handleRemoteSync(String destination, String source, Config config) {
        String url = destination.substring(8);
        String host;
        int port = 8740;
        String remotePath = "";
        if (url.contains("/")) {
            int slashIndex = url.indexOf("/");
            remotePath = url.substring(slashIndex);
            url = url.substring(0, slashIndex);
            if (remotePath.equals("/")) {
                remotePath = "";
            } else if (remotePath.startsWith("/")) {
                remotePath = remotePath.substring(1);
            }
        }
        if (url.contains(":")) {
            String[] hostPort = url.split(":");
            host = hostPort[0];
            try {
                port = Integer.parseInt(hostPort[1]);
            } catch (NumberFormatException e) {
                System.err.println("Invalid port number in URL: " + destination);
                System.err.println("Use: rsync://host:port/path or rsync://host/path");
                return;
            }
        } else {
            host = url;
        }
        System.out.println("Remote synchronization:");
        System.out.println("Host: " + host);
        System.out.println("Port: " + port);
        System.out.println("Remote path: " + (remotePath.isEmpty() ? "/" : remotePath));
        System.out.println("Local directory: " + source);
        try {
            SyncClient client = new SyncClient(host, port);
            client.syncWithServer(source, remotePath, config);
        } catch (Exception e) {
            System.err.println("Sync failed: " + e.getMessage());
            logVerboseException(e, config);
        }
    }

    private static void handleLocalSync(String source, String destination, Config config) {
        System.out.println("Local synchronization:");
        System.out.println("Source: " + source);
        System.out.println("Destination: " + destination);
        try {
            FileSyncer syncer = new FileSyncer(config);
            syncer.sync();
        } catch (Exception e) {
            System.err.println("Sync failed: " + e.getMessage());
            logVerboseException(e, config);
        }
    }

    private static void logVerboseException(Exception e, Config config) {
        if (config.isVerbose()) {
            System.err.println("Detailed error information:");
            for (StackTraceElement element : e.getStackTrace()) {
                System.err.println("at " + element);
            }
            if (e.getCause() != null) {
                System.err.println("Caused by: " + e.getCause().getMessage());
            }
        }
    }

    private static void printUsage() {
        System.out.println("Java Sync - File Synchronization");
        System.out.println("Full directory comparison support");
        System.out.println();
        System.out.println("Usage: java SyncClient <source> <destination> [options]");
        System.out.println();
        System.out.println("Local synchronization:");
        System.out.println("java SyncClient /source/path /destination/path [options]");
        System.out.println();
        System.out.println("Remote synchronization:");
        System.out.println("java SyncClient /local/path sync://host:port/remote/path [options]");
        System.out.println();

        System.out.println("Options:");
        System.out.println("-r Recursive synchronization (default: true)");
        System.out.println("-v Verbose output");
        System.out.println("--delete Delete extra files in destination");
        System.out.println("--no-checksum Disable checksum verification");
        System.out.println("--dry-run Show what would be done without making changes");
        System.out.println("-h, --help Show this help message");
        System.out.println();

        System.out.println("Examples:");
        System.out.println("Local sync:  java SyncClient C:\\source C:\\destination -v --delete");
        System.out.println("Remote sync: java SyncClient C:\\local sync://localhost:8740/ -v");
        System.out.println("Dry run:     java SyncClient C:\\src C:\\dst --dry-run -v");
        System.out.println("Remote with path: java SyncClient C:\\local sync://server:8740/docs -v");
    }
}
