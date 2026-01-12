package otus.rsync;

import java.io.*;
import java.util.*;

public class FileComparator {
    public static Map<Integer, Long> generateFileSignature(File file, int blockSize) throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("File cannot be null");
        }
        Map<Integer, Long> signature = new HashMap<>();
        if (!file.exists()) {
            return signature;
        }
        List<byte[]> blocks = FileUtils.readFileInBlocks(file, blockSize);
        for (int i = 0; i < blocks.size(); i++) {
            byte[] block = blocks.get(i);
            if (block != null) {
                long checksum = FileUtils.calculateBlockChecksum(block);
                signature.put(i, checksum);
            }
        }
        return signature;
    }

    public static List<Integer> findDifferences(File sourceFile, @SuppressWarnings("unused") File destFile, Map<Integer, Long> destinationSignature, int blockSize) throws IOException {
        if (sourceFile == null || destinationSignature == null) {
            throw new IllegalArgumentException("Source file and signature cannot be null");
        }
        List<Integer> differentBlocks = new ArrayList<>();
        if (!sourceFile.exists()) {
            differentBlocks.addAll(destinationSignature.keySet());
            return differentBlocks;
        }
        List<byte[]> sourceBlocks = FileUtils.readFileInBlocks(sourceFile, blockSize);
        int sourceBlockCount = sourceBlocks.size();
        for (int i = 0; i < sourceBlockCount; i++) {
            byte[] block = sourceBlocks.get(i);
            if (block == null) {
                differentBlocks.add(i);
                continue;
            }
            long sourceChecksum = FileUtils.calculateBlockChecksum(block);
            Long destinationChecksum = destinationSignature.get(i);
            if (destinationChecksum == null || sourceChecksum != destinationChecksum) {
                differentBlocks.add(i);
            }
        }
        for (Integer blockIndex : destinationSignature.keySet()) {
            if (blockIndex >= sourceBlockCount) {
                differentBlocks.add(blockIndex);
            }
        }
        return differentBlocks;
    }

    public static boolean needsUpdate(File source, File destination) throws IOException {
        if (source == null) {
            return false;
        }
        if (!source.exists()) {
            throw new FileNotFoundException("Source file does not exist: " + source.getPath());
        }
        if (destination == null || !destination.exists()) {
            return true;
        }
        if (source.length() != destination.length()) {
            return true;
        }
        if (Math.abs(source.lastModified() - destination.lastModified()) > 1000) {
            return true;
        }
        String sourceHash = FileUtils.calculateFileHash(source);
        String destinationHash = FileUtils.calculateFileHash(destination);
        return !sourceHash.equals(destinationHash);
    }
}
