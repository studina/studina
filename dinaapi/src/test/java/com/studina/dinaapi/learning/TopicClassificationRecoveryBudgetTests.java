package com.studina.dinaapi.learning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;

import com.studina.dinaapi.ai.llm.LlmClient;
import com.studina.dinaapi.ai.llm.LlmRequest;
import com.studina.dinaapi.ai.llm.LlmResponse;
import com.studina.dinaapi.ai.rag.AiProviderErrorMapper.HttpFailure;
import com.studina.dinaapi.auth.DirectusAuthorizationService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TopicClassificationRecoveryBudgetTests {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sharesThreeAttemptsBetweenTransientFailuresAndCorrection(boolean exhausted) {
        var llm = mock(LlmClient.class);
        var invalid = new LlmResponse("{\"existing_topic_ids\":[\"algoritmo\"]}", "google-genai", "model");
        var valid = new LlmResponse("{\"existing_topic_ids\":[\"topic\"],\"new_topics\":[]}", "google-genai", "model");
        var sequence = when(llm.generate(any())).thenThrow(new HttpFailure(503, null, false));
        if (exhausted) sequence.thenThrow(new HttpFailure(503, null, false)).thenReturn(invalid);
        else sequence.thenReturn(invalid, valid);
        var topic = new Topic("topic", "subject", "Variables", "Almacenar datos.");
        List<Topic> associated = new ArrayList<>();
        var service = new TopicCatalogService(mock(DirectusAuthorizationService.class), llm) {
            @Override public List<Topic> listForSubject(String subjectId) { return List.of(topic); }
            @Override public void associateFile(String fileId, Topic candidate) { associated.add(candidate); }
        };

        if (exhausted) {
            assertThatThrownBy(() -> service.detectAndAssociate("subject", "file", "Contenido", "user"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(associated).isEmpty();
        } else {
            assertThat(service.detectAndAssociate("subject", "file", "Contenido", "user")).containsExactly(topic);
            assertThat(associated).containsExactly(topic);
        }
        verify(llm, times(3)).generate(any(LlmRequest.class));
    }
}
