package otus.rsync;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.CRC32;

public class FileUtils {
    public static String calculateFileHash(File file) throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("File cannot be null");
        }
        if (!file.exists()) {
            throw new FileNotFoundException("File does not exist: " + file.getPath());
        }
        if (!file.isFile()) {
            throw new IOException("Path is not a file: " + file.getPath());
        }
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            try (FileInputStream fis = new FileInputStream(file);
                 BufferedInputStream bis = new BufferedInputStream(fis)) {
                byte[] buffer = new byte[8192];
                int bytesRead;
                while ((bytesRead = bis.read(buffer)) != -1) {
                    md.update(buffer, 0, bytesRead);
                }
            }
            byte[] hashBytes = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hashBytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return calculateCRC32Hash(file);
        }
    }

    private static String calculateCRC32Hash(File file) throws IOException {
        CRC32 crc = new CRC32();
        try (FileInputStream fis = new FileInputStream(file);
             BufferedInputStream bis = new BufferedInputStream(fis)) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = bis.read(buffer)) != -1) {
                crc.update(buffer, 0, bytesRead);
            }
        }
        return Long.toHexString(crc.getValue());
    }

    public static long calculateBlockChecksum(byte[] data) {
        Objects.requireNonNull(data, "Data cannot be null");
        if (data.length == 0) {
            return 0L;
        }
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    public static List<byte[]> readFileInBlocks(File file, int blockSize) throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("File cannot be null");
        }
        if (!file.exists()) {
            throw new FileNotFoundException("File does not exist: " + file.getPath());
        }
        if (blockSize <= 0) {
            throw new IllegalArgumentException("Block size must be positive, got: " + blockSize);
        }
        List<byte[]> blocks = new ArrayList<>();
        try (FileInputStream fis = new FileInputStream(file);
             BufferedInputStream bis = new BufferedInputStream(fis)) {
            byte[] buffer = new byte[blockSize];
            int bytesRead;
            while ((bytesRead = bis.read(buffer)) != -1) {
                if (bytesRead < blockSize) {
                    byte[] lastBlock = new byte[bytesRead];
                    System.arraycopy(buffer, 0, lastBlock, 0, bytesRead);
                    blocks.add(lastBlock);
                } else {
                    blocks.add(buffer.clone());
                }
            }
        }
        return blocks;
    }

    public static List<File> listFilesRecursive(File directory) throws IOException {
        List<File> files = new ArrayList<>();
        if (directory == null || !directory.exists() || !directory.isDirectory()) {
            return files;
        }
        try {
            Files.walkFileTree(directory.toPath(), new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    files.add(file.toFile());
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    System.err.println("Failed to access file: " + file + " - " + exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (SecurityException e) {
            System.err.println("Security exception accessing directory: " + directory + " - " + e.getMessage());
        }
        return files;
    }

    public static List<String> listFilePathsRecursive(File rootDir) throws IOException {
        List<String> filePaths = new ArrayList<>();
        if (rootDir == null || !rootDir.exists() || !rootDir.isDirectory() || !rootDir.canRead()) {
            return filePaths;
        }
        List<File> allFiles = listFilesRecursive(rootDir);
        String canonicalRoot = rootDir.getCanonicalPath();
        for (File file : allFiles) {
            String canonicalFile = file.getCanonicalPath();
            if (canonicalFile.startsWith(canonicalRoot)) {
                String relativePath = canonicalFile.substring(canonicalRoot.length());
                if (relativePath.startsWith(File.separator)) {
                    relativePath = relativePath.substring(1);
                }
                relativePath = relativePath.replace(File.separator, "/");
                filePaths.add(relativePath);
            }
        }
        return filePaths;
    }

    public static void createParentDirectories(File file) {
        if (file == null) {
            return;
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            boolean created = parent.mkdirs();
            if (!created) {
                System.err.println("Could not create parent directories for: " + file.getPath());
            }
        }
    }

    public static void copyFileWithProgress(File source, File destination, boolean verbose) throws IOException {
        if (source == null || !source.exists()) {
            throw new FileNotFoundException("Source file does not exist");
        }
        createParentDirectories(destination);
        if (verbose) {
            System.out.println("Copying: " + source.getPath() + " -> " + destination.getPath());
        }
        try (FileInputStream fis = new FileInputStream(source);
             FileOutputStream fos = new FileOutputStream(destination);
             BufferedInputStream bis = new BufferedInputStream(fis);
             BufferedOutputStream bos = new BufferedOutputStream(fos)) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            long totalBytes = 0;
            long fileSize = source.length();
            while ((bytesRead = bis.read(buffer)) != -1) {
                bos.write(buffer, 0, bytesRead);
                totalBytes += bytesRead;
                if (verbose && fileSize > 0) {
                    int progress = (int) ((totalBytes * 100) / fileSize);
                    System.out.printf("\rProgress: %d%%", progress);
                }
            }
            if (verbose && fileSize > 0) {
                System.out.println();
            }
        }
        boolean success = destination.setLastModified(source.lastModified());
        if (!success && verbose) {
            System.err.println("Could not set last modified time for: " + destination.getPath());
        }
    }
}
