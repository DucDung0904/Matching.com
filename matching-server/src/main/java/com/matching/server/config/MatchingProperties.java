package com.matching.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Toàn bộ tham số thuật toán Matching đọc từ application.yml (prefix: app.matching).
 * Tuân thủ Nguyên tắc bắt buộc #4: Không hard-code bất kỳ trọng số, ngưỡng, thời gian hay giới hạn nào trong mã nguồn.
 */
@Component
@ConfigurationProperties(prefix = "app.matching")
public class MatchingProperties {

    private String algoVersion = "prior-v1.0";
    private int swipeRateLimitPerMinute = 20;
    private HardFilter hardFilter = new HardFilter();
    private Weights weights = new Weights();
    private Scoring scoring = new Scoring();
    private Daily daily = new Daily();
    private Connect connect = new Connect();

    public static class HardFilter {
        private int skipCooldownDays = 14;
        private int smallPoolSkipCooldownDays = 7;
        private int smallPoolThreshold = 15;
        private int connectPairCooldownHours = 24;

        public int getSkipCooldownDays() { return skipCooldownDays; }
        public void setSkipCooldownDays(int skipCooldownDays) { this.skipCooldownDays = skipCooldownDays; }

        public int getSmallPoolSkipCooldownDays() { return smallPoolSkipCooldownDays; }
        public void setSmallPoolSkipCooldownDays(int smallPoolSkipCooldownDays) { this.smallPoolSkipCooldownDays = smallPoolSkipCooldownDays; }

        public int getSmallPoolThreshold() { return smallPoolThreshold; }
        public void setSmallPoolThreshold(int smallPoolThreshold) { this.smallPoolThreshold = smallPoolThreshold; }

        public int getConnectPairCooldownHours() { return connectPairCooldownHours; }
        public void setConnectPairCooldownHours(int connectPairCooldownHours) { this.connectPairCooldownHours = connectPairCooldownHours; }
    }

    public static class Weights {
        private double interests = 0.30;
        private double questionnaire = 0.20;
        private double relationshipGoal = 0.15;
        private double learnedAffinity = 0.15;
        private double activity = 0.10;
        private double responseRate = 0.05;
        private double profileCompletion = 0.05;

        public double getInterests() { return interests; }
        public void setInterests(double interests) { this.interests = interests; }

        public double getQuestionnaire() { return questionnaire; }
        public void setQuestionnaire(double questionnaire) { this.questionnaire = questionnaire; }

        public double getRelationshipGoal() { return relationshipGoal; }
        public void setRelationshipGoal(double relationshipGoal) { this.relationshipGoal = relationshipGoal; }

        public double getLearnedAffinity() { return learnedAffinity; }
        public void setLearnedAffinity(double learnedAffinity) { this.learnedAffinity = learnedAffinity; }

        public double getActivity() { return activity; }
        public void setActivity(double activity) { this.activity = activity; }

        public double getResponseRate() { return responseRate; }
        public void setResponseRate(double responseRate) { this.responseRate = responseRate; }

        public double getProfileCompletion() { return profileCompletion; }
        public void setProfileCompletion(double profileCompletion) { this.profileCompletion = profileCompletion; }
    }

    public static class Scoring {
        private int minLikedForAffinity = 2;
        private double activityHalfLifeHours = 24.0;
        private double defaultResponseRate = 0.50;
        private int logisticMinLabeledImpressions = 200;
        private double logisticMinAucImprovement = 0.01;

        public int getMinLikedForAffinity() { return minLikedForAffinity; }
        public void setMinLikedForAffinity(int minLikedForAffinity) { this.minLikedForAffinity = minLikedForAffinity; }

        public double getActivityHalfLifeHours() { return activityHalfLifeHours; }
        public void setActivityHalfLifeHours(double activityHalfLifeHours) { this.activityHalfLifeHours = activityHalfLifeHours; }

        public double getDefaultResponseRate() { return defaultResponseRate; }
        public void setDefaultResponseRate(double defaultResponseRate) { this.defaultResponseRate = defaultResponseRate; }

        public int getLogisticMinLabeledImpressions() { return logisticMinLabeledImpressions; }
        public void setLogisticMinLabeledImpressions(int logisticMinLabeledImpressions) { this.logisticMinLabeledImpressions = logisticMinLabeledImpressions; }

        public double getLogisticMinAucImprovement() { return logisticMinAucImprovement; }
        public void setLogisticMinAucImprovement(double logisticMinAucImprovement) { this.logisticMinAucImprovement = logisticMinAucImprovement; }
    }

    public static class Daily {
        private String cron = "0 5 0 * * *";
        private int picksCount = 5;
        private int dailyExposureCap = 8;
        private int newUserBoostDays = 3;
        private double newUserBoostBonus = 0.08;
        private double mmrLambda = 0.70;
        private int explorationRankMin = 6;
        private int explorationRankMax = 20;
        private double explorationTemperature = 0.15;

        public String getCron() { return cron; }
        public void setCron(String cron) { this.cron = cron; }

        public int getPicksCount() { return picksCount; }
        public void setPicksCount(int picksCount) { this.picksCount = picksCount; }

        public int getDailyExposureCap() { return dailyExposureCap; }
        public void setDailyExposureCap(int dailyExposureCap) { this.dailyExposureCap = dailyExposureCap; }

        public int getNewUserBoostDays() { return newUserBoostDays; }
        public void setNewUserBoostDays(int newUserBoostDays) { this.newUserBoostDays = newUserBoostDays; }

        public double getNewUserBoostBonus() { return newUserBoostBonus; }
        public void setNewUserBoostBonus(double newUserBoostBonus) { this.newUserBoostBonus = newUserBoostBonus; }

        public double getMmrLambda() { return mmrLambda; }
        public void setMmrLambda(double mmrLambda) { this.mmrLambda = mmrLambda; }

        public int getExplorationRankMin() { return explorationRankMin; }
        public void setExplorationRankMin(int explorationRankMin) { this.explorationRankMin = explorationRankMin; }

        public int getExplorationRankMax() { return explorationRankMax; }
        public void setExplorationRankMax(int explorationRankMax) { this.explorationRankMax = explorationRankMax; }

        public double getExplorationTemperature() { return explorationTemperature; }
        public void setExplorationTemperature(double explorationTemperature) { this.explorationTemperature = explorationTemperature; }
    }

    public static class Connect {
        private long tickIntervalMs = 1500;
        private double theta0 = 0.65;
        private double thetaMin = 0.40;
        private double gammaPerSecond = 0.005;
        private double betaStarvation = 0.30;
        private int maxWaitSeconds = 120;
        private int proposalTimeoutSeconds = 10;
        private int earlyEndThresholdSeconds = 30;
        private int minMessagesForSubstantiveChat = 3;
        private int rateLimitActionsPerMinute = 20;

        public long getTickIntervalMs() { return tickIntervalMs; }
        public void setTickIntervalMs(long tickIntervalMs) { this.tickIntervalMs = tickIntervalMs; }

        public double getTheta0() { return theta0; }
        public void setTheta0(double theta0) { this.theta0 = theta0; }

        public double getThetaMin() { return thetaMin; }
        public void setThetaMin(double thetaMin) { this.thetaMin = thetaMin; }

        public double getGammaPerSecond() { return gammaPerSecond; }
        public void setGammaPerSecond(double gammaPerSecond) { this.gammaPerSecond = gammaPerSecond; }

        public double getBetaStarvation() { return betaStarvation; }
        public void setBetaStarvation(double betaStarvation) { this.betaStarvation = betaStarvation; }

        public int getMaxWaitSeconds() { return maxWaitSeconds; }
        public void setMaxWaitSeconds(int maxWaitSeconds) { this.maxWaitSeconds = maxWaitSeconds; }

        public int getProposalTimeoutSeconds() { return proposalTimeoutSeconds; }
        public void setProposalTimeoutSeconds(int proposalTimeoutSeconds) { this.proposalTimeoutSeconds = proposalTimeoutSeconds; }

        public int getEarlyEndThresholdSeconds() { return earlyEndThresholdSeconds; }
        public void setEarlyEndThresholdSeconds(int earlyEndThresholdSeconds) { this.earlyEndThresholdSeconds = earlyEndThresholdSeconds; }

        public int getMinMessagesForSubstantiveChat() { return minMessagesForSubstantiveChat; }
        public void setMinMessagesForSubstantiveChat(int minMessagesForSubstantiveChat) { this.minMessagesForSubstantiveChat = minMessagesForSubstantiveChat; }

        public int getRateLimitActionsPerMinute() { return rateLimitActionsPerMinute; }
        public void setRateLimitActionsPerMinute(int rateLimitActionsPerMinute) { this.rateLimitActionsPerMinute = rateLimitActionsPerMinute; }
    }

    public String getAlgoVersion() { return algoVersion; }
    public void setAlgoVersion(String algoVersion) { this.algoVersion = algoVersion; }

    public int getSwipeRateLimitPerMinute() { return swipeRateLimitPerMinute; }
    public void setSwipeRateLimitPerMinute(int swipeRateLimitPerMinute) { this.swipeRateLimitPerMinute = swipeRateLimitPerMinute; }

    public HardFilter getHardFilter() { return hardFilter; }
    public void setHardFilter(HardFilter hardFilter) { this.hardFilter = hardFilter; }

    public Weights getWeights() { return weights; }
    public void setWeights(Weights weights) { this.weights = weights; }

    public Scoring getScoring() { return scoring; }
    public void setScoring(Scoring scoring) { this.scoring = scoring; }

    public Daily getDaily() { return daily; }
    public void setDaily(Daily daily) { this.daily = daily; }

    public Connect getConnect() { return connect; }
    public void setConnect(Connect connect) { this.connect = connect; }
}
