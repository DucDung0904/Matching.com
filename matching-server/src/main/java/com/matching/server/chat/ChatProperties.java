package com.matching.server.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Cấu hình tập trung cho phân hệ Lịch sử Chat Local-First + Sync Lô + Hàng đợi Offline + Retention.
 * Mọi hằng số đều đọc từ application.yml (prefix = app.chat), tuyệt đối không hard-code trong logic.
 */
@Component
@ConfigurationProperties(prefix = "app.chat")
public class ChatProperties {

    private Sync sync = new Sync();
    private Retention retention = new Retention();
    private RateLimit rateLimit = new RateLimit();
    private Media media = new Media();

    public Sync getSync() { return sync; }
    public void setSync(Sync sync) { this.sync = sync; }

    public Retention getRetention() { return retention; }
    public void setRetention(Retention retention) { this.retention = retention; }

    public RateLimit getRateLimit() { return rateLimit; }
    public void setRateLimit(RateLimit rateLimit) { this.rateLimit = rateLimit; }

    public Media getMedia() { return media; }
    public void setMedia(Media media) { this.media = media; }

    public static class Sync {
        private boolean enabled = true;
        private int maxBatchSize = 100;
        private int maxBodyLength = 2000;
        private int maxRequestBytes = 524288;
        private int writeQueueCapacity = 512;
        private long writeQueueOfferTimeoutMs = 100L;
        private int writeWorkerThreads = 2;
        private long writeCoalesceMaxWaitMs = 15L;
        private int writeCoalesceMaxMessages = 200;
        private int retryAfterSeconds = 2;
        private int offlineTtlDays = 30;
        private int offlinePullDefaultLimit = 100;
        private int offlinePullMaxLimit = 500;
        private int historyDefaultLimit = 30;
        private int historyMaxLimit = 100;
        private long agentBatchIntervalMs = 3000L;
        private int agentBatchSize = 20;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public int getMaxBatchSize() { return maxBatchSize; }
        public void setMaxBatchSize(int maxBatchSize) { this.maxBatchSize = maxBatchSize; }

        public int getMaxBodyLength() { return maxBodyLength; }
        public void setMaxBodyLength(int maxBodyLength) { this.maxBodyLength = maxBodyLength; }

        public int getMaxRequestBytes() { return maxRequestBytes; }
        public void setMaxRequestBytes(int maxRequestBytes) { this.maxRequestBytes = maxRequestBytes; }

        public int getWriteQueueCapacity() { return writeQueueCapacity; }
        public void setWriteQueueCapacity(int writeQueueCapacity) { this.writeQueueCapacity = writeQueueCapacity; }

        public long getWriteQueueOfferTimeoutMs() { return writeQueueOfferTimeoutMs; }
        public void setWriteQueueOfferTimeoutMs(long writeQueueOfferTimeoutMs) { this.writeQueueOfferTimeoutMs = writeQueueOfferTimeoutMs; }

        public int getWriteWorkerThreads() { return writeWorkerThreads; }
        public void setWriteWorkerThreads(int writeWorkerThreads) { this.writeWorkerThreads = writeWorkerThreads; }

        public long getWriteCoalesceMaxWaitMs() { return writeCoalesceMaxWaitMs; }
        public void setWriteCoalesceMaxWaitMs(long writeCoalesceMaxWaitMs) { this.writeCoalesceMaxWaitMs = writeCoalesceMaxWaitMs; }

        public int getWriteCoalesceMaxMessages() { return writeCoalesceMaxMessages; }
        public void setWriteCoalesceMaxMessages(int writeCoalesceMaxMessages) { this.writeCoalesceMaxMessages = writeCoalesceMaxMessages; }

        public int getRetryAfterSeconds() { return retryAfterSeconds; }
        public void setRetryAfterSeconds(int retryAfterSeconds) { this.retryAfterSeconds = retryAfterSeconds; }

        public int getOfflineTtlDays() { return offlineTtlDays; }
        public void setOfflineTtlDays(int offlineTtlDays) { this.offlineTtlDays = offlineTtlDays; }

        public int getOfflinePullDefaultLimit() { return offlinePullDefaultLimit; }
        public void setOfflinePullDefaultLimit(int offlinePullDefaultLimit) { this.offlinePullDefaultLimit = offlinePullDefaultLimit; }

        public int getOfflinePullMaxLimit() { return offlinePullMaxLimit; }
        public void setOfflinePullMaxLimit(int offlinePullMaxLimit) { this.offlinePullMaxLimit = offlinePullMaxLimit; }

        public int getHistoryDefaultLimit() { return historyDefaultLimit; }
        public void setHistoryDefaultLimit(int historyDefaultLimit) { this.historyDefaultLimit = historyDefaultLimit; }

        public int getHistoryMaxLimit() { return historyMaxLimit; }
        public void setHistoryMaxLimit(int historyMaxLimit) { this.historyMaxLimit = historyMaxLimit; }

        public long getAgentBatchIntervalMs() { return agentBatchIntervalMs; }
        public void setAgentBatchIntervalMs(long agentBatchIntervalMs) { this.agentBatchIntervalMs = agentBatchIntervalMs; }

        public int getAgentBatchSize() { return agentBatchSize; }
        public void setAgentBatchSize(int agentBatchSize) { this.agentBatchSize = agentBatchSize; }
    }

    public static class Retention {
        private int days = 90;
        private int batchDeleteSize = 5000;
        private long batchPauseMs = 200L;
        private String cron = "0 15 3 * * *";
        private String offlineExpiryCron = "0 */10 * * * *";
        private boolean archiveBeforeDelete = false;
        private String archiveDir = "chat-archive";

        public int getDays() { return days; }
        public void setDays(int days) { this.days = days; }

        public int getBatchDeleteSize() { return batchDeleteSize; }
        public void setBatchDeleteSize(int batchDeleteSize) { this.batchDeleteSize = batchDeleteSize; }

        public long getBatchPauseMs() { return batchPauseMs; }
        public void setBatchPauseMs(long batchPauseMs) { this.batchPauseMs = batchPauseMs; }

        public String getCron() { return cron; }
        public void setCron(String cron) { this.cron = cron; }

        public String getOfflineExpiryCron() { return offlineExpiryCron; }
        public void setOfflineExpiryCron(String offlineExpiryCron) { this.offlineExpiryCron = offlineExpiryCron; }

        public boolean isArchiveBeforeDelete() { return archiveBeforeDelete; }
        public void setArchiveBeforeDelete(boolean archiveBeforeDelete) { this.archiveBeforeDelete = archiveBeforeDelete; }

        public String getArchiveDir() { return archiveDir; }
        public void setArchiveDir(String archiveDir) { this.archiveDir = archiveDir; }
    }

    public static class RateLimit {
        private int syncPerMinute = 120;
        private int historyPerMinute = 180;
        private int mediaPerMinute = 30;

        public int getSyncPerMinute() { return syncPerMinute; }
        public void setSyncPerMinute(int syncPerMinute) { this.syncPerMinute = syncPerMinute; }

        public int getHistoryPerMinute() { return historyPerMinute; }
        public void setHistoryPerMinute(int historyPerMinute) { this.historyPerMinute = historyPerMinute; }

        public int getMediaPerMinute() { return mediaPerMinute; }
        public void setMediaPerMinute(int mediaPerMinute) { this.mediaPerMinute = mediaPerMinute; }
    }

    public static class Media {
        private String provider = "local";
        private String storageDir = "chat-media-storage";
        private long maxFileBytes = 10L * 1024L * 1024L;
        private long maxTotalStorageBytes = 512L * 1024L * 1024L;
        private String cloudinaryCloudName = "";
        private String cloudinaryApiKey = "";
        private String cloudinaryApiSecret = "";
        private List<String> allowedMimeTypes = new ArrayList<>(List.of(
                "image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf", "text/plain"
        ));

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }

        public String getStorageDir() { return storageDir; }
        public void setStorageDir(String storageDir) { this.storageDir = storageDir; }

        public long getMaxFileBytes() { return maxFileBytes; }
        public void setMaxFileBytes(long maxFileBytes) { this.maxFileBytes = maxFileBytes; }

        public long getMaxTotalStorageBytes() { return maxTotalStorageBytes; }
        public void setMaxTotalStorageBytes(long maxTotalStorageBytes) { this.maxTotalStorageBytes = maxTotalStorageBytes; }

        public String getCloudinaryCloudName() { return cloudinaryCloudName; }
        public void setCloudinaryCloudName(String cloudinaryCloudName) { this.cloudinaryCloudName = cloudinaryCloudName; }

        public String getCloudinaryApiKey() { return cloudinaryApiKey; }
        public void setCloudinaryApiKey(String cloudinaryApiKey) { this.cloudinaryApiKey = cloudinaryApiKey; }

        public String getCloudinaryApiSecret() { return cloudinaryApiSecret; }
        public void setCloudinaryApiSecret(String cloudinaryApiSecret) { this.cloudinaryApiSecret = cloudinaryApiSecret; }

        public List<String> getAllowedMimeTypes() { return allowedMimeTypes; }
        public void setAllowedMimeTypes(List<String> allowedMimeTypes) { this.allowedMimeTypes = allowedMimeTypes; }
    }
}
