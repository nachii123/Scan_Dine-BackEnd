package com.jarvis.aiagent;

import com.example.scan_dineCustomer.enums.ReservationStatus;
import com.example.scan_dineCustomer.table.dto.ReservationRequest;
import com.example.scan_dineCustomer.table.dto.ReservationResponse;
import com.example.scan_dineCustomer.table.service.ReservationService;
import com.jarvis.aiagent.dto.ChatRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Table booking over chat.
 *
 * The model only extracts details from what the customer typed. The server decides
 * what is missing, writes every booking reply, and saves only after the customer
 * answers YES to a summary. No server-side session: the state is the conversation
 * history the client already sends, recognised by the {@link #PREFIX} on our replies.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationChatFlow {

    /** Sends OpenAI-style messages to the model and returns its full reply. */
    @FunctionalInterface
    public interface Llm {
        String complete(List<Map<String, String>> messages) throws IOException;
    }

    static final String PREFIX = "Table booking:";
    static final String CONFIRM_PREFIX = PREFIX + " please confirm.";

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final int MAX_PARTY_SIZE = 50;

    private static final Pattern INTENT = Pattern.compile(
            "\\b(reserve|reservation|booking|book (a |an |the |my )?(table|seat)s?|book for|(table|seat)s? for)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern YES = Pattern.compile(
            "\\s*(yes|yes please|y|confirm|confirmed|ok|okay|sure|haan)[\\s.!]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern CANCEL = Pattern.compile(
            "\\s*(no|cancel|stop|never ?mind|no thanks)( (it|booking|the booking))?[\\s.!]*", Pattern.CASE_INSENSITIVE);

    private static final String EXTRACT_INSTRUCTIONS = """
            Extract table booking details from the customer's messages.
            Today is %s (%s) and the current time is %s.
            Reply with only one JSON object with these keys:
            "name", "mobile", "partySize", "date" (yyyy-MM-dd), "from" (24-hour HH:mm), "to" (24-hour HH:mm).
            "from" and "to" are the start and end of the time window in which the customer will arrive.
            Use null for anything the customer has not said. Never guess or make up a value.
            If the customer corrected a value, use the latest one.
            """;

    private final ReservationService reservationService;
    private final ObjectMapper objectMapper;

    /** Returns the reply if this turn belongs to a booking, or empty for a normal menu question. */
    public Optional<String> handle(ChatRequest request, Llm llm) throws IOException {
        List<ChatRequest.ConversationMessage> history =
                request.getConversationHistory() == null ? List.of() : request.getConversationHistory();
        String message = request.getMessage();

        String lastReply = history.isEmpty() ? null : contentIfBooking(history.get(history.size() - 1));
        if (lastReply == null) {
            if (!INTENT.matcher(message).find()) return Optional.empty();
        } else if (CANCEL.matcher(message).matches()) {
            return Optional.of("Okay, I have not booked anything.");
        } else if (lastReply.startsWith(CONFIRM_PREFIX) && YES.matcher(message).matches()) {
            return Optional.of(save(request.getRestaurantId(), lastReply));
        }

        List<String> said = customerMessages(history, message);
        return Optional.of(nextReply(extract(said, history, llm), String.join("\n", said)));
    }

    private static String contentIfBooking(ChatRequest.ConversationMessage turn) {
        if (turn == null || !"assistant".equals(turn.getRole()) || turn.getContent() == null) return null;
        return turn.getContent().startsWith(PREFIX) ? turn.getContent() : null;
    }

    /** What the customer typed during the current booking only, so earlier chat cannot leak into it. */
    private static List<String> customerMessages(List<ChatRequest.ConversationMessage> history, String message) {
        List<String> said = new ArrayList<>();
        said.add(message);
        for (int i = history.size() - 1; i >= 1 && contentIfBooking(history.get(i)) != null; i -= 2) {
            ChatRequest.ConversationMessage previous = history.get(i - 1);
            if (previous == null || !"user".equals(previous.getRole()) || previous.getContent() == null) break;
            said.add(0, previous.getContent());
        }
        return said;
    }

    private Map<?, ?> extract(List<String> said, List<ChatRequest.ConversationMessage> history, Llm llm)
            throws IOException {
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        StringBuilder transcript = new StringBuilder();
        // Each earlier message is paired with the question we asked next, so short answers have context.
        int firstReply = history.size() - 2 * (said.size() - 1) + 1;
        for (int i = 0; i < said.size(); i++) {
            transcript.append("Customer: ").append(said.get(i)).append('\n');
            if (i < said.size() - 1) {
                transcript.append("Assistant: ").append(history.get(firstReply + 2 * i).getContent()).append('\n');
            }
        }

        String reply = llm.complete(List.of(
                Map.of("role", "system", "content", EXTRACT_INSTRUCTIONS.formatted(
                        now.toLocalDate(), now.getDayOfWeek(), now.toLocalTime().withSecond(0).withNano(0))),
                Map.of("role", "user", "content", transcript.toString())));

        int start = reply.indexOf('{');
        int end = reply.lastIndexOf('}');
        if (start >= 0 && end > start) {
            try {
                return objectMapper.readValue(reply.substring(start, end + 1), Map.class);
            } catch (JacksonException e) {
                log.warn("[AiAgent] Booking details were not valid JSON");
            }
        }
        return Map.of();
    }

    /** Asks for whatever is missing or invalid, otherwise shows the summary to confirm. */
    private String nextReply(Map<?, ?> details, String customerText) {
        List<String> missing = new ArrayList<>();

        // Name and mobile must really appear in the customer's text, in case the model invents them.
        String name = text(details.get("name")).replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 100
                || !customerText.toLowerCase().replaceAll("\\s+", " ").contains(name.toLowerCase())) {
            name = "";
            missing.add("your name");
        }

        String mobile = text(details.get("mobile")).replaceAll("\\D", "");
        if (mobile.length() < 10 || mobile.length() > 15
                || !customerText.replaceAll("[\\s\\-()+]", "").contains(mobile)) {
            missing.add("your mobile number");
        }

        int partySize = 0;
        try {
            partySize = Integer.parseInt(text(details.get("partySize")));
        } catch (NumberFormatException ignored) {
            // asked for below
        }
        if (partySize < 1 || partySize > MAX_PARTY_SIZE) {
            missing.add("the number of guests (1 to " + MAX_PARTY_SIZE + ")");
        }

        LocalDate date = null;
        LocalTime from = null;
        LocalTime to = null;
        try {
            date = LocalDate.parse(text(details.get("date")));
        } catch (DateTimeException ignored) {
            missing.add("the date");
        }
        try {
            from = LocalTime.parse(text(details.get("from")));
            to = LocalTime.parse(text(details.get("to")));
        } catch (DateTimeException ignored) {
            from = null;
            missing.add("the time window you will arrive in (for example 7:00 PM to 8:00 PM)");
        }

        if (from != null && !to.isAfter(from)) {
            missing.add("a time window that ends after it starts, on the same day");
        }
        if (date != null && from != null && !date.atTime(from).atZone(ZONE).toInstant().isAfter(Instant.now())) {
            missing.add("a date and time in the future");
        }

        if (!missing.isEmpty()) {
            return PREFIX + " please share " + String.join(", ", missing) + ". Say cancel to stop.";
        }
        return CONFIRM_PREFIX
                + "\nName: " + name
                + "\nMobile: " + mobile
                + "\nGuests: " + partySize
                + "\nDate: " + date
                + "\nArrival: " + from + " to " + to
                + "\nReply YES to confirm, or tell me what to change.";
    }

    /** Saves exactly what the customer saw in the summary. */
    private String save(String restaurantId, String summary) {
        Map<String, String> fields = new LinkedHashMap<>();
        summary.lines().forEach(line -> {
            int colon = line.indexOf(": ");
            if (colon > 0) fields.put(line.substring(0, colon), line.substring(colon + 2).trim());
        });

        ReservationRequest reservation = new ReservationRequest();
        try {
            LocalDate date = LocalDate.parse(fields.get("Date"));
            String[] window = fields.get("Arrival").split(" to ");
            reservation.setRestaurantId(restaurantId);
            reservation.setCustomerName(fields.get("Name"));
            reservation.setCustomerMobile(fields.get("Mobile"));
            reservation.setPartySize(Integer.parseInt(fields.get("Guests")));
            reservation.setReservedFor(date.atTime(LocalTime.parse(window[0])).atZone(ZONE).toInstant());
            reservation.setReservedUntil(date.atTime(LocalTime.parse(window[1])).atZone(ZONE).toInstant());

            // A repeated YES (for example a client retry) must not create a second booking.
            Optional<ReservationResponse> existing = reservationService
                    .getByMobile(reservation.getCustomerMobile()).stream()
                    .filter(r -> r.getStatus() == ReservationStatus.CONFIRMED
                            && restaurantId.equals(r.getRestaurantId())
                            && reservation.getReservedFor().equals(r.getReservedFor()))
                    .findFirst();
            ReservationResponse saved = existing.orElseGet(() -> reservationService.createReservation(reservation));

            return "Your table is reserved. Reference " + saved.getId() + ": " + fields.get("Guests")
                    + " guest(s) on " + date + ", arriving between " + window[0] + " and " + window[1] + ".";
        } catch (IllegalArgumentException | IllegalStateException e) {
            return PREFIX + " I could not book that. " + e.getMessage() + ". Please share a new date and time.";
        } catch (NullPointerException | DateTimeException | ArrayIndexOutOfBoundsException e) {
            return PREFIX + " I could not read that summary. Please share the booking details again.";
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
