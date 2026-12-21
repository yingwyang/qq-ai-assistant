package com.qqai.kb;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 群聊 RAG（P0 群内问答）配置。
 *
 * <p>C1 阶段只用到 {@code enabled} 与关键词召回参数；向量相关配置在 B 阶段启用。</p>
 */
@Component
@ConfigurationProperties(prefix = "kb")
public class KbProperties {

    /** 总开关：false 时对话链路完全不受影响（不检索、不拼证据块）。 */
    private boolean enabled = true;

    /** 六维分析（/analyze、/analyze-selected）是否附带检索到的历史背景片段（P2）。 */
    private boolean analysisHistory = true;

    public boolean isAnalysisHistory() { return analysisHistory; }
    public void setAnalysisHistory(boolean analysisHistory) { this.analysisHistory = analysisHistory; }

    /** 群日报生成时是否附带历史相关片段（P1）。 */
    private boolean digestHistory = true;

    public boolean isDigestHistory() { return digestHistory; }
    public void setDigestHistory(boolean digestHistory) { this.digestHistory = digestHistory; }

    private final Retrieval retrieval = new Retrieval();

    private final Embedding embedding = new Embedding();

    private final Maintenance maintenance = new Maintenance();

    private final Sync sync = new Sync();

    private final Qdrant qdrant = new Qdrant();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Retrieval getRetrieval() { return retrieval; }
    public Embedding getEmbedding() { return embedding; }
    public Maintenance getMaintenance() { return maintenance; }
    public Sync getSync() { return sync; }
    public Qdrant getQdrant() { return qdrant; }

    /** 本地 embedding sidecar 配置（B2 起使用）。 */
    public static class Embedding {
        private String baseUrl = "http://127.0.0.1:8099/v1";
        private String model = "BAAI/bge-small-zh-v1.5";
        private int dim = 512;
        private String localPath = "embedding/models/bge-small-zh-v1.5";
        private int timeoutMs = 3000;
        private boolean warmupOnStart = true;
        private int warmupTimeoutMs = 180000;

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getDim() { return dim; }
        public void setDim(int dim) { this.dim = dim; }
        public String getLocalPath() { return localPath; }
        public void setLocalPath(String localPath) { this.localPath = localPath; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
        public boolean isWarmupOnStart() { return warmupOnStart; }
        public void setWarmupOnStart(boolean warmupOnStart) { this.warmupOnStart = warmupOnStart; }
        public int getWarmupTimeoutMs() { return warmupTimeoutMs; }
        public void setWarmupTimeoutMs(int warmupTimeoutMs) { this.warmupTimeoutMs = warmupTimeoutMs; }
    }

    /** message_embedding 的保守巡检与孤儿清理；只删除消息事实源已失效的向量。 */
    public static class Maintenance {
        private boolean enabled = true;
        private String cleanupCron = "0 15 */6 * * ?";
        private int batchSize = 500;
        private int maxBatches = 20;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getCleanupCron() { return cleanupCron; }
        public void setCleanupCron(String cleanupCron) { this.cleanupCron = cleanupCron; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public int getMaxBatches() { return maxBatches; }
        public void setMaxBatches(int maxBatches) { this.maxBatches = maxBatches; }
    }

    /** 持久化向量同步任务的中继与重试参数。 */
    public static class Sync {
        private boolean enabled = true;
        private long relayIntervalMs = 5000;
        private int processingTimeoutSeconds = 120;
        private int maxBackoffSeconds = 300;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public long getRelayIntervalMs() { return relayIntervalMs; }
        public void setRelayIntervalMs(long relayIntervalMs) { this.relayIntervalMs = relayIntervalMs; }
        public int getProcessingTimeoutSeconds() { return processingTimeoutSeconds; }
        public void setProcessingTimeoutSeconds(int processingTimeoutSeconds) { this.processingTimeoutSeconds = processingTimeoutSeconds; }
        public int getMaxBackoffSeconds() { return maxBackoffSeconds; }
        public void setMaxBackoffSeconds(int maxBackoffSeconds) { this.maxBackoffSeconds = maxBackoffSeconds; }
    }

    public enum VectorMode { MYSQL, SHADOW, QDRANT }

    /** Qdrant 查询路径；默认关闭，确认影子对比后再切换。 */
    public static class Qdrant {
        private boolean enabled = false;
        private String url = "http://127.0.0.1:6333";
        private String collection = "qqai_messages_current";
        private String apiKey = "";
        private String modelVersion = "BAAI/bge-small-zh-v1.5@354763b9b1357bc9";
        private int timeoutMs = 1500;
        private long reconcileIntervalMs = 300000;
        private long driftWarnThreshold = 200;
        private VectorMode mode = VectorMode.MYSQL;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getCollection() { return collection; }
        public void setCollection(String collection) { this.collection = collection; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModelVersion() { return modelVersion; }
        public void setModelVersion(String modelVersion) { this.modelVersion = modelVersion; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
        public long getReconcileIntervalMs() { return reconcileIntervalMs; }
        public void setReconcileIntervalMs(long reconcileIntervalMs) { this.reconcileIntervalMs = reconcileIntervalMs; }
        public long getDriftWarnThreshold() { return driftWarnThreshold; }
        public void setDriftWarnThreshold(long driftWarnThreshold) { this.driftWarnThreshold = driftWarnThreshold; }
        public VectorMode getMode() { return mode; }
        public void setMode(VectorMode mode) { this.mode = mode; }
    }

    public static class Retrieval {
        /** 最终注入提示词的片段数。 */
        private int finalK = 5;
        /** 单片段最大字符数，超出截断。 */
        private int maxChars = 300;
        /** 每个检索词召回多少条候选（关键词降级路径使用；混合路径只取前 hybridKeywordK 条参与融合）。 */
        private int recallPerTerm = 200;
        /** 混合融合时关键词侧最多取多少条参与 RRF，避免扩大召回后噪声稀释向量结果。 */
        private int hybridKeywordK = 20;
        /** 向量召回多少条候选。 */
        private int recallK = 20;
        /** 一次查询最多用几个检索词。 */
        private int maxTerms = 5;
        /** 低于该分数的候选不注入。 */
        private double minScore = 0.8;
        /** 是否启用按群的向量解析缓存。 */
        private boolean vectorCacheEnabled = true;
        /** 向量缓存 TTL（秒）。 */
        private int vectorCacheTtlSeconds = 300;
        /** 最多缓存多少个群的向量（LRU）。 */
        private int vectorCacheMaxGroups = 2;
        /** 是否给生成链路补充命中消息前后的同群邻域背景；检索排名与评测锚点保持不变。 */
        private boolean neighborExpansionEnabled = true;
        /** 命中消息之前最多带入几条有效邻域消息（默认与开题「前后各 2 条」一致）。 */
        private int neighborBefore = 2;
        /** 命中消息之后最多带入几条有效邻域消息。 */
        private int neighborAfter = 2;
        /** 单条邻域消息的字符上限，避免一条长消息独占预算。 */
        private int neighborMaxChars = 120;
        /** 每个命中锚点的邻域消息合计字符预算（不含锚点正文），按离锚点由近到远分配。 */
        private int neighborTotalChars = 240;

        public int getFinalK() { return finalK; }
        public void setFinalK(int finalK) { this.finalK = finalK; }
        public int getMaxChars() { return maxChars; }
        public void setMaxChars(int maxChars) { this.maxChars = maxChars; }
        public int getRecallPerTerm() { return recallPerTerm; }
        public void setRecallPerTerm(int recallPerTerm) { this.recallPerTerm = recallPerTerm; }
        public int getHybridKeywordK() { return hybridKeywordK; }
        public void setHybridKeywordK(int hybridKeywordK) { this.hybridKeywordK = hybridKeywordK; }
        public int getRecallK() { return recallK; }
        public void setRecallK(int recallK) { this.recallK = recallK; }
        public int getMaxTerms() { return maxTerms; }
        public void setMaxTerms(int maxTerms) { this.maxTerms = maxTerms; }
        public double getMinScore() { return minScore; }
        public void setMinScore(double minScore) { this.minScore = minScore; }
        public boolean isVectorCacheEnabled() { return vectorCacheEnabled; }
        public void setVectorCacheEnabled(boolean vectorCacheEnabled) { this.vectorCacheEnabled = vectorCacheEnabled; }
        public int getVectorCacheTtlSeconds() { return vectorCacheTtlSeconds; }
        public void setVectorCacheTtlSeconds(int vectorCacheTtlSeconds) { this.vectorCacheTtlSeconds = vectorCacheTtlSeconds; }
        public int getVectorCacheMaxGroups() { return vectorCacheMaxGroups; }
        public void setVectorCacheMaxGroups(int vectorCacheMaxGroups) { this.vectorCacheMaxGroups = vectorCacheMaxGroups; }
        public boolean isNeighborExpansionEnabled() { return neighborExpansionEnabled; }
        public void setNeighborExpansionEnabled(boolean neighborExpansionEnabled) { this.neighborExpansionEnabled = neighborExpansionEnabled; }
        public int getNeighborBefore() { return neighborBefore; }
        public void setNeighborBefore(int neighborBefore) { this.neighborBefore = neighborBefore; }
        public int getNeighborAfter() { return neighborAfter; }
        public void setNeighborAfter(int neighborAfter) { this.neighborAfter = neighborAfter; }
        public int getNeighborMaxChars() { return neighborMaxChars; }
        public void setNeighborMaxChars(int neighborMaxChars) { this.neighborMaxChars = neighborMaxChars; }
        public int getNeighborTotalChars() { return neighborTotalChars; }
        public void setNeighborTotalChars(int neighborTotalChars) { this.neighborTotalChars = neighborTotalChars; }
    }
}
