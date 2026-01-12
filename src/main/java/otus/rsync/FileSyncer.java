package otus.rsync;

import java.io.*;
import java.util.*;

public class FileSyncer {
    private final Config config;

    public FileSyncer(Config config) {
        if (config == null) {
            throw new IllegalArgumentException("Config cannot be null");
        }
        this.config = config;
    }

    public void sync() throws IOException {
        File source = new File(config.getSourcePath());
        File destination = new File(config.getDestinationPath());
        if (!source.exists()) {
            throw new IOException("Source path does not exist: " + source.getPath());
        }
        if (config.isVerbose()) {
            System.out.println("Starting directory synchronization.......");
            System.out.println("Source: " + source.getAbsolutePath());
            System.out.println("Destination: " + destination.getAbsolutePath());
            System.out.println("Recursive: " + config.isRecursive());
            System.out.println("Delete extra files: " + config.isDelete());
            System.out.println("Use checksums: " + config.isChecksum());
            System.out.println("Dry run: " + config.isDryRun());
        }
        if (source.isFile()) {
            syncFile(source, destination);
        } else if (source.isDirectory()) {
            syncDirectory(source, destination);
        }
        if (config.isVerbose()) {
            System.out.println("Synchronization completed!");
        }
    }

    private void syncDirectory(File sourceDir, File destinationDir) throws IOException {
        if (config.isVerbose()) {
            System.out.println("\nComparing directories...");
        }
        DirectoryComparator.DirectoryDiff diff = DirectoryComparator.compareDirectories(sourceDir, destinationDir, config);
        if (config.isVerbose()) {
            System.out.println(diff);
        }
        if (!diff.hasChanges()) {
            if (config.isVerbose()) {
                System.out.println("Directories are already synchronized.");
            }
            return;
        }
        if (config.isDryRun()) {
            System.out.println("DRY RUN: " + diff.totalChanges() + " changes");
            System.out.println("New files: " + diff.getNewFiles().size());
            System.out.println("Modified files: " + diff.getModifiedFiles().size());
            System.out.println("Deleted files: " + diff.getDeletedFiles().size());
            return;
        }
        if (!destinationDir.exists()) {
            boolean created = destinationDir.mkdirs();
            if (!created && config.isVerbose()) {
                System.err.println("Could not create destination directory: " + destinationDir.getPath());
            }
        }
        processNewFiles(sourceDir, destinationDir, diff.getNewFiles());
        processModifiedFiles(sourceDir, destinationDir, diff.getModifiedFiles());
        if (config.isDelete()) {
            processDeletedFiles(destinationDir, diff.getDeletedFiles());
        }
        if (config.isVerbose()) {
            System.out.println("Processed " + diff.totalChanges() + " changes.");
        }
    }

    private void processNewFiles(File sourceDir, File destinationDir, List<DirectoryComparator.FileInfo> newFiles) throws IOException {
        for (DirectoryComparator.FileInfo fileInfo : newFiles) {
            File sourceFile = new File(sourceDir, fileInfo.getPath());
            File destFile = new File(destinationDir, fileInfo.getPath());
            if (fileInfo.isDirectory()) {
                if (config.isVerbose()) {
                    System.out.println("Creating directory: " + fileInfo.getPath());
                }
                boolean created = destFile.mkdirs();
                if (created) {
                    boolean timestampUpdated = destFile.setLastModified(fileInfo.getLastModified());
                    if (!timestampUpdated && config.isVerbose()) {
                        System.err.println("Could not set timestamp for directory: " + destFile.getPath());
                    }
                } else if (config.isVerbose()) {
                    System.err.println("Could not create directory: " + destFile.getPath());
                }
            } else {
                syncFile(sourceFile, destFile);
            }
        }
    }

    private void processModifiedFiles(File sourceDir, File destinationDir, List<DirectoryComparator.FileInfo> modifiedFiles) throws IOException {
        for (DirectoryComparator.FileInfo fileInfo : modifiedFiles) {
            if (fileInfo.isDirectory()) {
                File destFile = new File(destinationDir, fileInfo.getPath());
                if (destFile.exists()) {
                    boolean success = destFile.setLastModified(fileInfo.getLastModified());
                    if (config.isVerbose()) {
                        if (success) {
                            System.out.println("Updating directory time: " + fileInfo.getPath());
                        } else {
                            System.err.println("Could not update time for: " + fileInfo.getPath());
                        }
                    }
                }
            } else {
                File sourceFile = new File(sourceDir, fileInfo.getPath());
                File destFile = new File(destinationDir, fileInfo.getPath());
                syncFile(sourceFile, destFile);
            }
        }
    }

    private void processDeletedFiles(File destinationDir, List<DirectoryComparator.FileInfo> deletedFiles) {
        deletedFiles.sort((f1, f2) -> Integer.compare(f2.getPath().length(), f1.getPath().length()));
        for (DirectoryComparator.FileInfo fileInfo : deletedFiles) {
            File destFile = new File(destinationDir, fileInfo.getPath());
            if (config.isVerbose()) {
                System.out.println("Deleting: " + fileInfo.getPath() + (fileInfo.isDirectory() ? " [DIR]" : " [FILE]"));
            }
            if (fileInfo.isDirectory()) {
                deleteDirectoryRecursive(destFile);
            } else if (destFile.exists()) {
                boolean deleted = destFile.delete();
                if (!deleted && config.isVerbose()) {
                    System.err.println("Could not delete file: " + destFile.getPath());
                }
            }
        }
    }

    private void deleteDirectoryRecursive(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        if (dir.isDirectory()) {
            File[] children = dir.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteDirectoryRecursive(child);
                }
            }
        }
        if (dir.exists()) {
            boolean deleted = dir.delete();
            if (!deleted && config.isVerbose()) {
                System.err.println("Could not delete: " + dir.getPath());
            }
        }
    }

    private void syncFile(File sourceFile, File destFile) throws IOException {
        if (config.isVerbose()) {
            System.out.println("Processing file: " + sourceFile.getPath());
        }
        if (!FileComparator.needsUpdate(sourceFile, destFile)) {
            if (config.isVerbose()) {
                System.out.println("File is up to date");
            }
            return;
        }
        if (config.isDryRun()) {
            System.out.println("DRY RUN: Would sync file: " + sourceFile.getPath());
            return;
        }
        if (destFile.exists() && config.isChecksum()) {
            syncFileWithDelta(sourceFile, destFile);
        } else {
            FileUtils.copyFileWithProgress(sourceFile, destFile, config.isVerbose());
        }
    }

    private void syncFileWithDelta(File sourceFile, File destFile) throws IOException {
        if (config.isVerbose()) {
            System.out.println("Using delta synchronization for: " + sourceFile.getName());
        }
        if (!destFile.exists()) {
            if (config.isVerbose()) {
                System.out.println("Last file doesn't exist, copying whole file");
            }
            FileUtils.copyFileWithProgress(sourceFile, destFile, config.isVerbose());
            return;
        }
        Map<Integer, Long> destinationSignature = FileComparator.generateFileSignature(destFile, config.getBlockSize());
        List<Integer> differentBlocks = FileComparator.findDifferences(sourceFile, destFile,
                destinationSignature, config.getBlockSize());
        if (differentBlocks.isEmpty()) {
            if (config.isVerbose()) {
                System.out.println("The files are the same");
            }
            boolean timestampUpdated = destFile.setLastModified(sourceFile.lastModified());
            if (!timestampUpdated && config.isVerbose()) {
                System.err.println("Could not update file timestamp: " + destFile.getPath());
            }
            return;
        }
        if (config.isVerbose()) {
            System.out.println("Found " + differentBlocks.size() + " different blocks");
            long sourceSize = sourceFile.length();
            int totalBlocks = (int) Math.ceil((double) sourceSize / config.getBlockSize());
            double diffRatio = (double) differentBlocks.size() / totalBlocks;
            if (diffRatio > 0.7 && sourceSize > 1024 * 1024) {
                System.out.println("Differences detected, copying whole file may be faster");
            }
        }
        List<DeltaGenerator.DeltaBlock> delta = DeltaGenerator.generateDelta(sourceFile, differentBlocks, config.getBlockSize());
        DeltaGenerator.applyDelta(destFile, delta, config.getBlockSize());
        boolean success = destFile.setLastModified(sourceFile.lastModified());
        if (!success && config.isVerbose()) {
            System.err.println("Could not update file time: " + destFile.getPath());
        }
        if (config.isVerbose()) {
            System.out.println("Delta synchronization completed");
            if (destFile.exists()) {
                long destinationSize = destFile.length();
                long sourceSize = sourceFile.length();
                if (destinationSize == sourceSize) {
                    System.out.println("File size matches: " + sourceSize + " bytes");
                } else {
                    System.err.println("File size mismatch after delta sync. Source: " +
                            sourceSize + ", Destination: " + destinationSize);
                }
            }
        }
    }
}
