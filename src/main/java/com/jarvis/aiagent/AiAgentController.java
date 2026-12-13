package com.jarvis.aiagent;

import com.jarvis.aiagent.dto.ChatRequest;
import com.jarvis.aiagent.dto.ChatResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

/**
 * REST controller for the AI agent chat streaming endpoint.
 *
 * Endpoint : POST /api/ai/ask/stream
 * Auth     : public (no JWT required — see SecurityConfig)
 * Response : Server-Sent Events (text/event-stream)
 *
 * ---------------------------------------------------------------
 * CURL TEST EXAMPLE
 * ---------------------------------------------------------------
 * Basic question:
 *
 *   curl -N -X POST http://localhost:8080/dine_in_customer/api/ai/ask/stream \
 *     -H "Content-Type: application/json" \
 *     -d '{"restaurantId":"REST_12345678","message":"What is most ordered here?"}'
 *
 * With conversation history:
 *
 *   curl -N -X POST http://localhost:8080/dine_in_customer/api/ai/ask/stream \
 *     -H "Content-Type: application/json" \
 *     -d '{
 *       "restaurantId": "REST_12345678",
 *       "message": "What is the price of that item?",
 *       "conversationHistory": [
 *         {"role": "user",      "content": "What is most ordered here?"},
 *         {"role": "assistant", "content": "The most ordered available item is ..."}
 *       ]
 *     }'
 *
 * The -N flag disables curl buffering so you see each token as it arrives.
 *
 * Expected SSE output (one line per token):
 *   event: message
 *   data: The
 *
 *   event: message
 *   data:  is
 *   ...
 *   event: done
 *   data: [DONE]
 *
 * On error (e.g. bad API key):
 *   event: error
 *   data: Invalid or missing OpenRouter API key. Check your OPENROUTER_API_KEY environment variable.
 * ---------------------------------------------------------------
 */
@Slf4j
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Tag(name = "AI Agent", description = "Streaming chat powered by OpenRouter")
public class AiAgentController {

    /**
     * Timeout for the SSE connection.
     * 5 minutes should comfortably cover any model response; adjust if needed.
     */
    private static final long SSE_TIMEOUT_MS = 5 * 60 * 1_000L;

    private final AiAgentService aiAgentService;

    /**
     * POST /api/ai/ask/stream
     *
     * Accepts a user question (and optional conversation history) and streams
     * the AI response back token-by-token as Server-Sent Events.
     *
     * @param chatRequest JSON body with "restaurantId", "message" and optional "conversationHistory"
     * @return SseEmitter that pushes chunks as they arrive from OpenRouter
     */
    @Operation(
            summary = "Stream an AI response",
            description = "Sends the user's message to OpenRouter and streams the response " +
                          "back token-by-token via Server-Sent Events.",
            responses = {
                    @ApiResponse(responseCode = "200",
                            description = "SSE stream of AI tokens",
                            content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE)),
                    @ApiResponse(responseCode = "400", description = "Invalid request body")
            }
    )
    @PostMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamAiResponse(@RequestBody ChatRequest chatRequest) {
        log.info("[AiAgent] POST /api/ai/ask/stream — message preview: {}",
                truncate(chatRequest.getMessage(), 80));

        if (chatRequest.getMessage() == null || chatRequest.getMessage().isBlank()
                || chatRequest.getRestaurantId() == null || chatRequest.getRestaurantId().isBlank()) {
            // Return an emitter that immediately sends an error and closes
            SseEmitter errorEmitter = new SseEmitter(0L);
            try {
                errorEmitter.send(SseEmitter.event().name("error").data("message and restaurantId are required"));
            } catch (Exception ignored) { /* noop */ }
            errorEmitter.complete();
            return errorEmitter;
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);

        // Kick off the async streaming call
        aiAgentService.streamToEmitter(chatRequest, emitter);

        return emitter;
    }

    /**
     * POST /api/ai/ask
     *
     * Same as /ask/stream internally, but waits for the complete response and
     * returns it as plain JSON — no SSE, no streaming on the client side.
     *
     * Use this when you just need the full answer in one shot (e.g. server-side
     * processing, simple REST clients, or when streaming isn't needed).
     *
     * ---------------------------------------------------------------
     * CURL TEST EXAMPLE
     * ---------------------------------------------------------------
     *   curl -X POST http://localhost:8080/dine_in_customer/api/ai/ask \
     *     -H "Content-Type: application/json" \
     *     -d '{"restaurantId":"REST_12345678","message":"What is most ordered here?"}'
     *
     * Expected response:
     *   {
     *     "message": "What is most ordered here?",
     *     "response": "The most ordered available item is ..."
     *   }
     * ---------------------------------------------------------------
     *
     * @param chatRequest JSON body with "restaurantId", "message" and optional "conversationHistory"
     * @return {@link ChatResponse} with the full AI answer
     */
    @Operation(
            summary = "Get a complete AI response (non-streaming)",
            description = "Sends the user's message to OpenRouter and waits for the full " +
                          "response before returning it as a single JSON object.",
            responses = {
                    @ApiResponse(responseCode = "200",
                            description = "Full AI response",
                            content = @Content(
                                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ChatResponse.class))),
                    @ApiResponse(responseCode = "400", description = "Invalid request body"),
                    @ApiResponse(responseCode = "502", description = "OpenRouter API error"),
                    @ApiResponse(responseCode = "500", description = "Restaurant data could not be loaded")
            }
    )
    @PostMapping(value = "/ask", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ChatResponse> ask(@RequestBody ChatRequest chatRequest) {
        log.info("[AiAgent] POST /api/ai/ask — message preview: {}",
                truncate(chatRequest.getMessage(), 80));

        if (chatRequest.getMessage() == null || chatRequest.getMessage().isBlank()
                || chatRequest.getRestaurantId() == null || chatRequest.getRestaurantId().isBlank()) {
            return ResponseEntity.badRequest().body(
                    ChatResponse.builder()
                            .message(chatRequest.getMessage())
                            .response("message and restaurantId are required")
                            .build()
            );
        }

        try {
            String fullResponse = aiAgentService.getFullResponse(chatRequest);
            return ResponseEntity.ok(
                    ChatResponse.builder()
                            .message(chatRequest.getMessage())
                            .response(fullResponse)
                            .build()
            );
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ChatResponse.builder()
                    .message(chatRequest.getMessage()).response(e.getMessage()).build());
        } catch (DataAccessException e) {
            log.error("[AiAgent] Could not load restaurant data for {}", chatRequest.getRestaurantId(), e);
            return ResponseEntity.internalServerError().body(ChatResponse.builder()
                    .message(chatRequest.getMessage())
                    .response("Restaurant data is temporarily unavailable")
                    .build());
        } catch (IOException e) {
            log.error("[AiAgent] Error fetching full response: {}", e.getMessage());
            return ResponseEntity.status(502).body(
                    ChatResponse.builder()
                            .message(chatRequest.getMessage())
                            .response("AI service error: " + e.getMessage())
                            .build()
            );
        }
    }

    // ---------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------

    private String truncate(String s, int max) {
        if (s == null) return "(null)";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
