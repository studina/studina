package com.studina.dinaapi.ai.model_armor;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Model Armor rechaza el contenido vacío con INVALID_ARGUMENT, así que un prompt vacío
 * (como las indicaciones opcionales de las flashcards) no debe llegar a la API.
 */
class ModelArmorServiceTests {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\n\t"})
    void blankPromptIsSafeWithoutCallingModelArmor(String prompt) throws Exception {
        ModelArmorProperties properties = new ModelArmorProperties();
        properties.setEnabled(true);
        // Sin proyecto ni ubicación: si el servicio intentara llamar a la API, fallaría.
        ModelArmorService service = new ModelArmorService(properties);

        assertThat(service.isPromptSafe(service.sanitizeUserPrompt(prompt))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "explicá TCP"})
    void disabledModelArmorTreatsPromptAsSafe(String prompt) throws Exception {
        ModelArmorProperties properties = new ModelArmorProperties();
        properties.setEnabled(false);
        ModelArmorService service = new ModelArmorService(properties);

        assertThat(service.isPromptSafe(service.sanitizeUserPrompt(prompt))).isTrue();
    }
}
