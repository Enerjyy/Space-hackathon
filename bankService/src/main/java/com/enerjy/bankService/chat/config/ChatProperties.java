package com.enerjy.bankService.chat.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@ConfigurationProperties(prefix = "chat")
public class ChatProperties {
    private int streamDelayMs = 30;
    private int streamTimeoutMs = 120000;
    private int messageMaxLength = 2000;
    private List<String> allowedLinkHosts = List.of("example.com", "enerjy.example");
    private String internalToken = "";
    private List<String> corsAllowedOrigins = List.of("http://localhost:5173", "http://localhost:90", "http://localhost");

    public int getStreamDelayMs() { return streamDelayMs; }
    public void setStreamDelayMs(int streamDelayMs) { this.streamDelayMs = streamDelayMs; }
    
    public int getStreamTimeoutMs() { return streamTimeoutMs; }
    public void setStreamTimeoutMs(int streamTimeoutMs) { this.streamTimeoutMs = streamTimeoutMs; }
    
    public int getMessageMaxLength() { return messageMaxLength; }
    public void setMessageMaxLength(int messageMaxLength) { this.messageMaxLength = messageMaxLength; }
    
    public List<String> getAllowedLinkHosts() { return allowedLinkHosts; }
    public void setAllowedLinkHosts(List<String> allowedLinkHosts) { this.allowedLinkHosts = allowedLinkHosts; }
    
    public String getInternalToken() { return internalToken; }
    public void setInternalToken(String internalToken) { this.internalToken = internalToken; }
    
    public List<String> getCorsAllowedOrigins() { return corsAllowedOrigins; }
    public void setCorsAllowedOrigins(List<String> corsAllowedOrigins) { this.corsAllowedOrigins = corsAllowedOrigins; }
}