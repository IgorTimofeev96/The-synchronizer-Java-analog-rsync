package otus.rsync;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

public class DirectoryComparator {
    public static DirectoryDiff compareDirectories(File sourceDir, File destinationDir, Config config) throws IOException {
        if (sourceDir == null || config == null) {
            throw new IllegalArgumentException("Source directory and config cannot be null");
        }
        DirectoryDiff diff = new DirectoryDiff();
        if (!sourceDir.exists()) {
            throw new IOException("Source directory does not exist: " + sourceDir.getPath());
        }
        Map<String, FileInfo> sourceFiles = scanDirectory(sourceDir, config);
        Map<String, FileInfo> destinationFiles = new HashMap<>();
        if (destinationDir != null && destinationDir.exists()) {
            destinationFiles = scanDirectory(destinationDir, config);
        }
        for (Map.Entry<String, FileInfo> entry : sourceFiles.entrySet()) {
            String relativePath = normalizePath(entry.getKey());
            FileInfo sourceInfo = entry.getValue();
            sourceInfo.setPath(relativePath);
            FileInfo destinationInfo = destinationFiles.get(relativePath);
            if (destinationInfo == null) {
                diff.getNewFiles().add(sourceInfo);
            } else {
                destinationInfo.setPath(relativePath);
                if (filesDiffer(sourceInfo, destinationInfo, config)) {
                    diff.getModifiedFiles().add(sourceInfo);
                }
                destinationFiles.remove(relativePath);
            }
        }
        for (FileInfo deletedFile : destinationFiles.values()) {
            deletedFile.setPath(normalizePath(deletedFile.getPath()));
            diff.getDeletedFiles().add(deletedFile);
        }
        return diff;
    }

    private static Map<String, FileInfo> scanDirectory(File rootDir, Config config) throws IOException {
        Map<String, FileInfo> fileMap = new HashMap<>();
        if (rootDir == null || !rootDir.exists() || !rootDir.isDirectory()) {
            return fileMap;
        }
        try {
            Files.walkFileTree(rootDir.toPath(), new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!Files.isReadable(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (!dir.equals(rootDir.toPath())) {
                        FileInfo info = new FileInfo();
                        String relativePath = rootDir.toPath().relativize(dir).toString();
                        info.setPath(normalizePath(relativePath));
                        info.setDirectory(true);
                        info.setSize(0);
                        info.setLastModified(attrs.lastModifiedTime().toMillis());
                        fileMap.put(info.getPath(), info);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!Files.isReadable(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    FileInfo info = new FileInfo();
                    String relativePath = rootDir.toPath().relativize(file).toString();
                    info.setPath(normalizePath(relativePath));
                    info.setDirectory(false);
                    info.setSize(attrs.size());
                    info.setLastModified(attrs.lastModifiedTime().toMillis());
                    if (config.isChecksum()) {
                        try {
                            info.setChecksum(FileUtils.calculateFileHash(file.toFile()));
                        } catch (IOException e) {
                            info.setChecksum("");
                        }
                    }
                    fileMap.put(info.getPath(), info);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    System.err.println("Failed to access file: " + file + " - " + exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (SecurityException e) {
            System.err.println("Security exception accessing directory: " + rootDir + " - " + e.getMessage());
        }
        return fileMap;
    }

    private static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        return path.replace("\\", "/");
    }

    private static boolean filesDiffer(FileInfo source, FileInfo destination, Config config) {
        if (source == null || destination == null) {
            return true;
        }
        boolean sourceIsDir = source.isDirectory();
        if (sourceIsDir != destination.isDirectory()) {
            return true;
        }
        if (sourceIsDir) {
            return source.getLastModified() != destination.getLastModified();
        }
        if (source.getSize() != destination.getSize()) {
            return true;
        }
        if (config.isChecksum()) {
            String sourceHash = source.getChecksum() != null ? source.getChecksum() : "";
            String destinationHash = destination.getChecksum() != null ? destination.getChecksum() : "";
            if (!sourceHash.isEmpty() && !destinationHash.isEmpty()) {
                return !sourceHash.equals(destinationHash);
            }
        }
        return source.getLastModified() != destination.getLastModified();
    }

    public static class FileInfo {
        private String path;
        private boolean isDirectory;
        private long size;
        private long lastModified;
        private String checksum;

        public String getPath() {
            return path != null ? path : "";
        }

        public void setPath(String path) {
            this.path = path;
        }

        public boolean isDirectory() {
            return isDirectory;
        }

        public void setDirectory(boolean directory) {
            isDirectory = directory;
        }

        public long getSize() {
            return size;
        }

        public void setSize(long size) {
            this.size = size;
        }

        public long getLastModified() {
            return lastModified;
        }

        public void setLastModified(long lastModified) {
            this.lastModified = lastModified;
        }

        public String getChecksum() {
            return checksum != null ? checksum : "";
        }

        public void setChecksum(String checksum) {
            this.checksum = checksum;
        }

        @Override
        public String toString() {
            return (isDirectory ? "[DIR] " : "[FILE] ") + path +
                    " (size: " + size + ", mod: " + lastModified + ")";
        }
    }

    public static class DirectoryDiff {
        private final List<FileInfo> newFiles = new ArrayList<>();
        private final List<FileInfo> modifiedFiles = new ArrayList<>();
        private final List<FileInfo> deletedFiles = new ArrayList<>();

        public List<FileInfo> getNewFiles() {
            return newFiles;
        }

        public List<FileInfo> getModifiedFiles() {
            return modifiedFiles;
        }

        public List<FileInfo> getDeletedFiles() {
            return deletedFiles;
        }

        public boolean hasChanges() {
            return !newFiles.isEmpty() || !modifiedFiles.isEmpty() || !deletedFiles.isEmpty();
        }

        public int totalChanges() {
            return newFiles.size() + modifiedFiles.size() + deletedFiles.size();
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("Directory Differences:\n");
            if (!newFiles.isEmpty()) {
                sb.append("New files (").append(newFiles.size()).append("):\n");
                for (FileInfo file : newFiles) {
                    sb.append("+").append(file).append("\n");
                }
            }
            if (!modifiedFiles.isEmpty()) {
                sb.append("Modified files (").append(modifiedFiles.size()).append("):\n");
                for (FileInfo file : modifiedFiles) {
                    sb.append("M").append(file).append("\n");
                }
            }
            if (!deletedFiles.isEmpty()) {
                sb.append("  Deleted files (").append(deletedFiles.size()).append("):\n");
                for (FileInfo file : deletedFiles) {
                    sb.append("-").append(file).append("\n");
                }
            }
            if (!hasChanges()) {
                sb.append("No differences found\n");
            }
            return sb.toString();
        }
    }
}
