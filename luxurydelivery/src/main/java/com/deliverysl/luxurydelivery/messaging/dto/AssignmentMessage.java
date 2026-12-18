package com.deliverysl.luxurydelivery.messaging.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AssignmentMessage(UUID messageId, UUID clientMessageId, int sequence, Sender sender,
                                String text, Instant createdAt) {
    public static final int MAX_TEXT_LENGTH = 1000;
    public static final int MAX_THREAD_MESSAGES = 500;
    public static final int MAX_PAGE_SIZE = 100;

    public enum Sender { CLIENT, RIDER }

    public record Send(UUID clientMessageId, @Schema(minLength = 1, maxLength = MAX_TEXT_LENGTH) String text) {
        @Override
        public String toString() {
            return "AssignmentMessage.Send";
        }
    }

    public record Page(List<AssignmentMessage> items, int nextAfter, boolean hasNext) {
        @Override
        public String toString() {
            return "AssignmentMessage.Page";
        }
    }

    public record CurrentAssignment(UUID assignmentId) {}

    @Override
    public String toString() {
        return "AssignmentMessage";
    }
}
