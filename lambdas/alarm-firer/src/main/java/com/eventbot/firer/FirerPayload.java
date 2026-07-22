package com.eventbot.firer;

import java.util.List;

/**
 * Matches the payload built by InteractionsHandler.buildFirerPayload(). AWS Lambda's Java
 * runtime deserializes the incoming event into this POJO automatically (via Jackson),
 * so field names here must line up with the JSON keys - hence the getters/setters.
 */
public class FirerPayload {

    private String id;
    private String channelId;
    private String message;
    private String repeatType;
    private List<String> userIds;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getChannelId() {
        return channelId;
    }

    public void setChannelId(String channelId) {
        this.channelId = channelId;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getRepeatType() {
        return repeatType;
    }

    public void setRepeatType(String repeatType) {
        this.repeatType = repeatType;
    }

    public List<String> getUserIds() {
        return userIds;
    }

    public void setUserIds(List<String> userIds) {
        this.userIds = userIds;
    }
}
