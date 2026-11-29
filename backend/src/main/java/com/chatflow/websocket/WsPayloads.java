package com.chatflow.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds outgoing frames. A frame is serialised once and the same TextMessage is written to every recipient. */
@Component
public class WsPayloads {

    private final ObjectMapper mapper;

    public WsPayloads(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Flattens a DTO into the frame: {"type": ..., ...dto fields}. */
    public TextMessage of(EventType type, Object dto) {
        ObjectNode node = dto == null ? mapper.createObjectNode() : mapper.valueToTree(dto);
        ObjectNode out = mapper.createObjectNode();
        out.put("type", type.name());
        out.setAll(node);
        return text(out);
    }

    /** Flattened DTO plus extra top-level fields (e.g. {@code replay=true}). */
    public TextMessage of(EventType type, Object dto, Map<String, ?> extra) {
        ObjectNode out = mapper.createObjectNode();
        out.put("type", type.name());
        out.setAll((ObjectNode) mapper.valueToTree(dto));
        out.setAll((ObjectNode) mapper.valueToTree(extra));
        return text(out);
    }

    public TextMessage of(EventType type, Map<String, ?> fields) {
        ObjectNode out = mapper.createObjectNode();
        out.put("type", type.name());
        out.setAll((ObjectNode) mapper.valueToTree(fields));
        return text(out);
    }

    /** Ordered map from alternating key/value pairs; null values are omitted. */
    public static Map<String, Object> fields(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    public TextMessage error(String code, String message, String clientMessageId) {
        ObjectNode out = mapper.createObjectNode();
        out.put("type", EventType.ERROR.name());
        out.put("code", code);
        out.put("message", message);
        if (clientMessageId != null) out.put("clientMessageId", clientMessageId);
        out.put("timestamp", Instant.now().toString());
        return text(out);
    }

    private TextMessage text(ObjectNode node) {
        try {
            return new TextMessage(mapper.writeValueAsString(node));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise frame", e);
        }
    }
}
