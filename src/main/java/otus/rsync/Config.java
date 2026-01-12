package otus.rsync;

public class Config {
    private final String sourcePath;
    private final String destinationPath;
    private boolean recursive = true;
    private boolean delete = false;
    private boolean verbose = false;
    private boolean checksum = true;
    private final int blockSize = 1024;
    private boolean dryRun = false;

    public Config(String sourcePath, String destinationPath) {
        if (sourcePath == null || destinationPath == null) {
            throw new IllegalArgumentException("Source and destination paths cannot be null");
        }
        this.sourcePath = sourcePath;
        this.destinationPath = destinationPath;
    }

    public String getSourcePath() {
        return sourcePath;
    }

    public String getDestinationPath() {
        return destinationPath;
    }

    public boolean isRecursive() {
        return recursive;
    }

    public void setRecursive(boolean recursive) {
        this.recursive = recursive;
    }

    public boolean isDelete() {
        return delete;
    }

    public void setDelete(boolean delete) {
        this.delete = delete;
    }

    public boolean isVerbose() {
        return verbose;
    }

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }

    public boolean isChecksum() {
        return checksum;
    }

    public void setChecksum(boolean checksum) {
        this.checksum = checksum;
    }

    public int getBlockSize() {
        return blockSize;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }
}