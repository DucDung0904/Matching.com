package com.matching.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Cấu hình phân hệ mô phỏng 24 người dùng trực tuyến (prefix: app.demo.simulation).
 * Mọi tham số trễ, ngưỡng và bật/tắt nằm trong application.yml, không hard-code.
 */
@Component
@ConfigurationProperties(prefix = "app.demo.simulation")
public class DemoSimulationProperties {

    private boolean enabled = false;
    private boolean purgeOnStartup = false;
    private String personaPassword = "DemoSim#2026!";
    private String emailDomain = "sim.matching.local";
    private long heartbeatIntervalMs = 60000L;

    private boolean likeBackEnabled = true;
    private double likeBackThreshold = 0.55;
    private long likeBackDelayMinMs = 1500L;
    private long likeBackDelayMaxMs = 3500L;

    private boolean liveConnectEnabled = true;
    private long liveConnectJoinDelayMs = 2000L;
    private long liveConnectAcceptDelayMs = 1500L;
    private double liveConnectContinueThreshold = 0.45;

    private boolean chatReplyEnabled = true;
    private long chatReplyDelayMinMs = 1500L;
    private long chatReplyDelayMaxMs = 3000L;
    private int chatMaxAutoRepliesPerConversation = 6;

    private boolean refreshPendingDailyPicksOnBoot = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isPurgeOnStartup() {
        return purgeOnStartup;
    }

    public void setPurgeOnStartup(boolean purgeOnStartup) {
        this.purgeOnStartup = purgeOnStartup;
    }

    public String getPersonaPassword() {
        return personaPassword;
    }

    public void setPersonaPassword(String personaPassword) {
        this.personaPassword = personaPassword;
    }

    public String getEmailDomain() {
        return emailDomain;
    }

    public void setEmailDomain(String emailDomain) {
        this.emailDomain = emailDomain;
    }

    public long getHeartbeatIntervalMs() {
        return heartbeatIntervalMs;
    }

    public void setHeartbeatIntervalMs(long heartbeatIntervalMs) {
        this.heartbeatIntervalMs = heartbeatIntervalMs;
    }

    public boolean isLikeBackEnabled() {
        return likeBackEnabled;
    }

    public void setLikeBackEnabled(boolean likeBackEnabled) {
        this.likeBackEnabled = likeBackEnabled;
    }

    public double getLikeBackThreshold() {
        return likeBackThreshold;
    }

    public void setLikeBackThreshold(double likeBackThreshold) {
        this.likeBackThreshold = likeBackThreshold;
    }

    public long getLikeBackDelayMinMs() {
        return likeBackDelayMinMs;
    }

    public void setLikeBackDelayMinMs(long likeBackDelayMinMs) {
        this.likeBackDelayMinMs = likeBackDelayMinMs;
    }

    public long getLikeBackDelayMaxMs() {
        return likeBackDelayMaxMs;
    }

    public void setLikeBackDelayMaxMs(long likeBackDelayMaxMs) {
        this.likeBackDelayMaxMs = likeBackDelayMaxMs;
    }

    public boolean isLiveConnectEnabled() {
        return liveConnectEnabled;
    }

    public void setLiveConnectEnabled(boolean liveConnectEnabled) {
        this.liveConnectEnabled = liveConnectEnabled;
    }

    public long getLiveConnectJoinDelayMs() {
        return liveConnectJoinDelayMs;
    }

    public void setLiveConnectJoinDelayMs(long liveConnectJoinDelayMs) {
        this.liveConnectJoinDelayMs = liveConnectJoinDelayMs;
    }

    public long getLiveConnectAcceptDelayMs() {
        return liveConnectAcceptDelayMs;
    }

    public void setLiveConnectAcceptDelayMs(long liveConnectAcceptDelayMs) {
        this.liveConnectAcceptDelayMs = liveConnectAcceptDelayMs;
    }

    public double getLiveConnectContinueThreshold() {
        return liveConnectContinueThreshold;
    }

    public void setLiveConnectContinueThreshold(double liveConnectContinueThreshold) {
        this.liveConnectContinueThreshold = liveConnectContinueThreshold;
    }

    public boolean isChatReplyEnabled() {
        return chatReplyEnabled;
    }

    public void setChatReplyEnabled(boolean chatReplyEnabled) {
        this.chatReplyEnabled = chatReplyEnabled;
    }

    public long getChatReplyDelayMinMs() {
        return chatReplyDelayMinMs;
    }

    public void setChatReplyDelayMinMs(long chatReplyDelayMinMs) {
        this.chatReplyDelayMinMs = chatReplyDelayMinMs;
    }

    public long getChatReplyDelayMaxMs() {
        return chatReplyDelayMaxMs;
    }

    public void setChatReplyDelayMaxMs(long chatReplyDelayMaxMs) {
        this.chatReplyDelayMaxMs = chatReplyDelayMaxMs;
    }

    public int getChatMaxAutoRepliesPerConversation() {
        return chatMaxAutoRepliesPerConversation;
    }

    public void setChatMaxAutoRepliesPerConversation(int chatMaxAutoRepliesPerConversation) {
        this.chatMaxAutoRepliesPerConversation = chatMaxAutoRepliesPerConversation;
    }

    public boolean isRefreshPendingDailyPicksOnBoot() {
        return refreshPendingDailyPicksOnBoot;
    }

    public void setRefreshPendingDailyPicksOnBoot(boolean refreshPendingDailyPicksOnBoot) {
        this.refreshPendingDailyPicksOnBoot = refreshPendingDailyPicksOnBoot;
    }
}
