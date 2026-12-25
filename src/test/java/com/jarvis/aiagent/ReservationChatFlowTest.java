package com.jarvis.aiagent;

import com.example.scan_dineCustomer.table.dto.ReservationRequest;
import com.example.scan_dineCustomer.table.dto.ReservationResponse;
import com.example.scan_dineCustomer.table.service.ReservationService;
import com.jarvis.aiagent.dto.ChatRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ReservationChatFlowTest {

    private final ReservationService service = mock(ReservationService.class);
    private final ReservationChatFlow flow = new ReservationChatFlow(service, new ObjectMapper());
    private final List<ChatRequest.ConversationMessage> history = new ArrayList<>();
    private final String tomorrow = LocalDate.now().plusDays(2).toString();

    private String say(String message, String modelJson) throws IOException {
        String reply = flow.handle(new ChatRequest(message, "REST_1", history), m -> modelJson).orElse(null);
        history.add(new ChatRequest.ConversationMessage("user", message));
        history.add(new ChatRequest.ConversationMessage("assistant", reply == null ? "menu answer" : reply));
        return reply;
    }

    private String fullDetails() {
        return "{\"name\":\"Asha\",\"mobile\":\"9876543210\",\"partySize\":4,\"date\":\"" + tomorrow
                + "\",\"from\":\"19:00\",\"to\":\"20:00\"}";
    }

    @Test
    void menuQuestionsAreLeftToTheMenuAgent() throws IOException {
        assertThat(say("What is the best dish?", "")).isNull();
    }

    @Test
    void asksForDetailsThenSavesOnlyAfterYes() throws IOException {
        assertThat(say("I want to reserve a table", "{}")).contains("your name", "mobile", "guests", "date");

        String summary = say("Asha, 9876543210, 4 people, " + tomorrow + " 7 to 8 pm", fullDetails());
        assertThat(summary).startsWith(ReservationChatFlow.CONFIRM_PREFIX);
        verify(service, never()).createReservation(any());

        ReservationResponse saved = new ReservationResponse();
        saved.setId("RES_ABC");
        when(service.getByMobile("9876543210")).thenReturn(List.of());
        when(service.createReservation(any())).thenReturn(saved);

        assertThat(say("yes", "")).contains("RES_ABC");
        ArgumentCaptor<ReservationRequest> captor = ArgumentCaptor.forClass(ReservationRequest.class);
        verify(service).createReservation(captor.capture());
        assertThat(captor.getValue().getCustomerName()).isEqualTo("Asha");
        assertThat(captor.getValue().getPartySize()).isEqualTo(4);
        assertThat(Duration.between(captor.getValue().getReservedFor(), captor.getValue().getReservedUntil()))
                .isEqualTo(Duration.ofHours(1));
    }

    @Test
    void inventedNameAndMobileAreRejected() throws IOException {
        assertThat(say("book a table", fullDetails())).contains("your name", "your mobile number");
    }

    @Test
    void cancelSavesNothing() throws IOException {
        say("book a table", "{}");
        assertThat(say("cancel", "")).contains("not booked");
        verifyNoInteractions(service);
    }
}
