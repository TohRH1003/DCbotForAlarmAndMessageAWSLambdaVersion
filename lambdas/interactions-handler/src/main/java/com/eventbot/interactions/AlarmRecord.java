package com.eventbot.interactions;

import java.util.List;

public record AlarmRecord(
        String id,
        String guildId,
        String channelId,
        String scheduleName,
        String message,
        List<String> userIds,
        long triggerEpochMillis,
        String repeatType
) {
}
