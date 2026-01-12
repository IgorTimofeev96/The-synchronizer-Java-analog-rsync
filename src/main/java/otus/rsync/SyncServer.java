package otus.rsync;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class SyncServer {
    private final int port;
    private final String rootDirectory;
    private ServerSocket serverSocket;
    private final ExecutorService threadPool;
    private volatile boolean running;

    public SyncServer(int port, String rootDirectory) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Port must be between 1 and 65535");
        }
        if (rootDirectory == null || rootDirectory.trim().isEmpty()) {
            throw new IllegalArgumentException("Root directory cannot be null or empty");
        }

        this.port = port;
        this.rootDirectory = rootDirectory;
        this.threadPool = Executors.newFixedThreadPool(10);
        this.running = false;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        serverSocket.setReuseAddress(true);
        running = true;

        System.out.println("Sync server started on port " + port);
        System.out.println("Root directory: " + rootDirectory);
        System.out.println("Server ready for connections...");

        while (running) {
            try {
                Socket clientSocket = serverSocket.accept();
                if (running) {
                    threadPool.submit(new ClientHandler(clientSocket));
                } else {
                    clientSocket.close();
                }
            } catch (SocketException e) {
                if (running) {
                    System.err.println("Socket error: " + e.getMessage());
                }
            } catch (IOException e) {
                if (running) {
                    System.err.println("Accept error: " + e.getMessage());
                }
            }
        }
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            System.err.println("Error closing server socket: " + e.getMessage());
        }

        threadPool.shutdown();
        try {
            if (!threadPool.awaitTermination(10, TimeUnit.SECONDS)) {
                threadPool.shutdownNow();
                if (!threadPool.awaitTermination(5, TimeUnit.SECONDS)) {
                    System.err.println("Thread pool did not terminate");
                }
            }
        } catch (InterruptedException e) {
            threadPool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        System.out.println("Server stopped");
    }

    private class ClientHandler implements Runnable {
        private final Socket clientSocket;

        public ClientHandler(Socket clientSocket) {
            this.clientSocket = clientSocket;
        }

        @Override
        public void run() {
            String clientInfo = clientSocket.getInetAddress().getHostAddress() + ":" + clientSocket.getPort();
            System.out.println("Client connected: " + clientInfo);

            try (ObjectInputStream ois = new ObjectInputStream(clientSocket.getInputStream());
                 ObjectOutputStream oos = new ObjectOutputStream(clientSocket.getOutputStream())) {

                clientSocket.setSoTimeout(30000);
                String command;

                try {
                    Object obj = ois.readObject();
                    if (!(obj instanceof String)) {
                        oos.writeObject("Invalid command format");
                        return;
                    }
                    command = (String) obj;
                    System.out.println("Client " + clientInfo + " command: " + command);
                } catch (EOFException e) {
                    System.out.println("Client " + clientInfo + " disconnected unexpectedly");
                    return;
                } catch (ClassNotFoundException e) {
                    oos.writeObject("Invalid protocol - expected String command");
                    return;
                } catch (SocketTimeoutException e) {
                    oos.writeObject("Connection timeout");
                    return;
                }

                switch (command) {
                    case "SYNC":
                        handleSyncRequest(ois, oos, clientInfo);
                        break;
                    case "LIST":
                        handleListRequest(ois, oos, clientInfo);
                        break;
                    case "SIGNATURE":
                        handleSignatureRequest(ois, oos, clientInfo);
                        break;
                    case "DELTA":
                        handleDeltaRequest(ois, oos, clientInfo);
                        break;
                    case "INFO":
                        handleInfoRequest(oos, clientInfo);
                        break;
                    case "PING":
                        handlePingRequest(oos, clientInfo);
                        break;
                    default:
                        oos.writeObject("Unknown command: " + command);
                        System.out.println("Client " + clientInfo + " sent unknown command: " + command);
                }
            } catch (IOException e) {
                if (!e.getMessage().contains("socket closed") &&
                        !e.getMessage().contains("Connection reset") &&
                        !e.getMessage().contains("timeout")) {
                    System.err.println("Client handler error for " + clientInfo + ": " + e.getMessage());
                }
            } catch (Exception e) {
                System.err.println("Unexpected error handling client " + clientInfo + ": " + e.getMessage());
            } finally {
                try {
                    if (!clientSocket.isClosed()) {
                        clientSocket.close();
                    }
                } catch (IOException e) {
                    System.out.println("Ignore error socket");
                }
                System.out.println("Client disconnected: " + clientInfo);
            }
        }

        private void handleSyncRequest(ObjectInputStream ois, ObjectOutputStream oos, String clientInfo) throws IOException {
            String relativePath;
            try {
                Object obj = ois.readObject();
                if (!(obj instanceof String)) {
                    oos.writeObject("Invalid file path format");
                    return;
                }
                relativePath = (String) obj;
            } catch (EOFException | ClassNotFoundException e) {
                oos.writeObject("Missing file path");
                return;
            }

            if (isInvalidPath(relativePath)) {
                oos.writeObject("Invalid file path");
                System.out.println("Client " + clientInfo + " sent invalid path: " + relativePath);
                return;
            }

            File sourceFile = new File(rootDirectory, relativePath);

            if (isInvalidFile(sourceFile, clientInfo)) {
                oos.writeObject("File not found or access denied");
                return;
            }

            System.out.println("Client " + clientInfo + " syncing file: " + relativePath +
                    " (" + sourceFile.length() + " bytes)");

            oos.writeObject("OK");
            oos.writeLong(sourceFile.length());
            oos.flush();

            try (FileInputStream fis = new FileInputStream(sourceFile);
                 BufferedInputStream bis = new BufferedInputStream(fis)) {

                byte[] buffer = new byte[8192];
                int bytesRead;
                long totalSent = 0;

                while ((bytesRead = bis.read(buffer)) != -1) {
                    oos.write(buffer, 0, bytesRead);
                    totalSent += bytesRead;
                    if (totalSent % 65536 == 0) {
                        oos.flush();
                    }
                }
                oos.flush();

                System.out.println("File sent to " + clientInfo + ": " + relativePath + " (" + totalSent + " bytes)");
            } catch (IOException e) {
                System.err.println("Error sending file to " + clientInfo + ": " + e.getMessage());
            }
        }

        private void handleListRequest(ObjectInputStream ois, ObjectOutputStream oos, String clientInfo)
                throws IOException {
            String requestedPath;
            try {
                Object obj = ois.readObject();
                if (!(obj instanceof String)) {
                    oos.writeObject("Invalid path parameter format");
                    return;
                }
                requestedPath = (String) obj;
            } catch (EOFException | ClassNotFoundException e) {
                oos.writeObject("Missing path parameter");
                return;
            }

            if (requestedPath.equals("/") || requestedPath.isEmpty()) {
                requestedPath = "";
            }

            if (isInvalidPath(requestedPath)) {
                oos.writeObject("Invalid path");
                return;
            }

            File requestDir = new File(rootDirectory, requestedPath);

            if (isInvalidDirectory(requestDir)) {
                oos.writeObject("Directory not found or access denied");
                return;
            }

            System.out.println("Client " + clientInfo + " listing directory: " + requestedPath);

            try {
                List<String> fileList = FileUtils.listFilePathsRecursive(requestDir);

                oos.writeObject("OK");
                oos.writeObject(fileList);
                oos.flush();

                System.out.println("Sent file list to " + clientInfo + ": " + fileList.size() + " files");
            } catch (IOException e) {
                oos.writeObject("Cannot list directory: " + e.getMessage());
                System.err.println("Listing directory for " + clientInfo + ": " + e.getMessage());
            }
        }

        private void handleSignatureRequest(ObjectInputStream ois, ObjectOutputStream oos, String clientInfo) throws IOException {
            String relativePath;
            int blockSize;

            try {
                Object obj = ois.readObject();
                if (!(obj instanceof String)) {
                    oos.writeObject("Invalid file path format");
                    return;
                }
                relativePath = (String) obj;
                blockSize = ois.readInt();
            } catch (EOFException | ClassNotFoundException e) {
                oos.writeObject("Missing parameters");
                return;
            }

            if (isInvalidPath(relativePath)) {
                oos.writeObject("Invalid file path");
                return;
            }

            File sourceFile = new File(rootDirectory, relativePath);
            if (isInvalidFile(sourceFile, clientInfo)) {
                oos.writeObject("File not found or access denied");
                return;
            }

            try {
                Map<Integer, Long> signature = FileComparator.generateFileSignature(sourceFile, blockSize);
                oos.writeObject("OK");
                oos.writeObject(signature);
                oos.flush();

                System.out.println("Client " + clientInfo + " requested signature for: " + relativePath);
            } catch (IOException e) {
                oos.writeObject("Cannot generate signature: " + e.getMessage());
            }
        }

        private void handleDeltaRequest(ObjectInputStream ois, ObjectOutputStream oos, String clientInfo) throws IOException {
            String relativePath;
            List<Integer> differentBlocks;
            int blockSize;

            try {
                Object pathObj = ois.readObject();
                if (!(pathObj instanceof String)) {
                    oos.writeObject("Invalid file path format");
                    return;
                }
                relativePath = (String) pathObj;

                Object blocksObj = ois.readObject();
                if (!(blocksObj instanceof List)) {
                    oos.writeObject("Invalid blocks format");
                    return;
                }
                @SuppressWarnings("unchecked")
                List<Integer> tempBlocks = (List<Integer>) blocksObj;
                differentBlocks = tempBlocks;

                blockSize = ois.readInt();
            } catch (EOFException | ClassNotFoundException e) {
                oos.writeObject("Missing parameters");
                return;
            }

            if (isInvalidPath(relativePath)) {
                oos.writeObject("Invalid file path");
                return;
            }

            File sourceFile = new File(rootDirectory, relativePath);
            if (isInvalidFile(sourceFile, clientInfo)) {
                oos.writeObject("File not found or access denied");
                return;
            }

            try {
                List<DeltaGenerator.DeltaBlock> delta = DeltaGenerator.generateDelta(sourceFile, differentBlocks, blockSize);

                oos.writeObject("OK");
                oos.writeObject(delta);
                oos.flush();

                System.out.println("Client " + clientInfo + " requested delta for: " + relativePath +
                        " (" + differentBlocks.size() + " blocks)");
            } catch (IOException e) {
                oos.writeObject("Cannot generate delta: " + e.getMessage());
            }
        }

        private void handleInfoRequest(ObjectOutputStream oos, String clientInfo) throws IOException {
            System.out.println("Client " + clientInfo + " requested server info");

            Map<String, Object> info = new HashMap<>();
            info.put("server", "Java Sync Server");
            info.put("version", "1.0");
            info.put("rootDirectory", rootDirectory);
            info.put("port", port);
            info.put("timestamp", System.currentTimeMillis());

            oos.writeObject("OK");
            oos.writeObject(info);
            oos.flush();
        }

        private void handlePingRequest(ObjectOutputStream oos, String clientInfo) throws IOException {
            System.out.println("Client " + clientInfo + " ping");
            oos.writeObject("OK");
            oos.writeObject("pong");
            oos.flush();
        }

        private boolean isInvalidPath(String path) {
            return path == null || path.contains("..") || path.startsWith("/");
        }

        private boolean isInvalidFile(File file, String clientInfo) {
            if (!file.exists() || file.isDirectory()) {
                return true;
            }

            try {
                String canonicalFile = file.getCanonicalPath();
                String canonicalRoot = new File(rootDirectory).getCanonicalPath();
                boolean isOutsideRoot = !canonicalFile.startsWith(canonicalRoot);

                if (isOutsideRoot) {
                    System.out.println("Client " + clientInfo + " attempted path traversal: " +
                            file.getPath());
                }
                return isOutsideRoot;
            } catch (IOException e) {
                return true;
            }
        }

        private boolean isInvalidDirectory(File dir) {
            if (!dir.exists() || !dir.isDirectory()) {
                return true;
            }

            try {
                String canonicalDir = dir.getCanonicalPath();
                String canonicalRoot = new File(rootDirectory).getCanonicalPath();
                return !canonicalDir.startsWith(canonicalRoot);
            } catch (IOException e) {
                return true;
            }
        }
    }

    public static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            printUsage();
            return;
        }

        for (String arg : args) {
            if ("-h".equals(arg) || "--help".equals(arg) || "/?".equals(arg)) {
                printUsage();
                return;
            }
        }

        String rootDir;
        int port;

        if (args.length == 1) {
            rootDir = args[0];
            try {
                port = findFreePort();
                System.out.println("Automatically selected port: " + port);
            } catch (IOException e) {
                System.err.println("Cannot find free port: " + e.getMessage());
                return;
            }
        } else if (args.length == 2) {
            String arg1 = args[0];
            String arg2 = args[1];

            try {
                port = Integer.parseInt(arg2);
                if (port < 1 || port > 65535) {
                    System.err.println("Port must be between 1 and 65535");
                    return;
                }
                rootDir = arg1;
            } catch (NumberFormatException e) {
                try {
                    port = Integer.parseInt(arg1);
                    if (port < 1 || port > 65535) {
                        System.err.println("Port must be between 1 and 65535");
                        return;
                    }
                    rootDir = arg2;
                } catch (NumberFormatException e2) {
                    System.err.println("Invalid arguments. Expected: <port> <root_directory> or <root_directory> <port>");
                    printUsage();
                    return;
                }
            }
        } else {
            System.err.println("Too many arguments");
            printUsage();
            return;
        }

        File rootDirFile = new File(rootDir);
        if (!rootDirFile.exists()) {
            System.out.println("Creating root directory: " + rootDir);
            if (!rootDirFile.mkdirs()) {
                System.err.println("Cannot create root directory: " + rootDir);
                return;
            }
        }

        if (!rootDirFile.isDirectory()) {
            System.err.println("Root path is not a directory: " + rootDir);
            return;
        }

        if (!rootDirFile.canRead()) {
            System.err.println("Cannot read root directory: " + rootDir);
            return;
        }

        try {
            SyncServer server = new SyncServer(port, rootDirFile.getCanonicalPath());

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("\nShutting down server...");
                server.stop();
            }));

            System.out.println("=".repeat(50));
            System.out.println("Java Sync Server");
            System.out.println("Port: " + port);
            System.out.println("Root directory: " + rootDirFile.getCanonicalPath());
            System.out.println("=".repeat(50));
            System.out.println("Press Ctrl+C to stop the server");

            server.start();
        } catch (BindException e) {
            System.err.println("Cannot bind to port " + port + " - it may already be in use");
            System.err.println("Try a different port or close the application using port " + port);
        } catch (IOException e) {
            System.err.println("Starting server: " + e.getMessage());
        }
    }

    private static void printUsage() {
        System.out.println("Java Sync Server");
        System.out.println("=================");
        System.out.println();
        System.out.println("Usage:");
        System.out.println("java SyncServer <root_directory> [port]");
        System.out.println("java SyncServer <port> <root_directory>");
        System.out.println("java SyncServer -h | --help | /?");
        System.out.println();
        System.out.println("Arguments:");
        System.out.println("root_directory  Directory to share (created if doesn't exist)");
        System.out.println("Port to listen on (1-65535, default: auto-select)");
        System.out.println();
        System.out.println("Examples:");
        System.out.println("java SyncServer C:/shared                    # Auto port");
        System.out.println("java SyncServer C:/shared 8730               # Port 8740");
        System.out.println("java SyncServer 8740 C:/shared               # Same as above");
        System.out.println("java SyncServer ./shared 8888                # Relative path");
        System.out.println();
        System.out.println("Client connection URL:");
        System.out.println("rsync://localhost:<port>/                     # Root directory");
        System.out.println("rsync://<server-ip>:<port>/path               # Specific path");
    }
}
