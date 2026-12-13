package com.studina.dinaapi.learning;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TopicClassificationTextPolicyTests {
    private static final String DOCUMENT = "Las estructuras de control repiten instrucciones con ciclos.";

    static Stream<Arguments> unrelatedScripts() {
        return Stream.of(
                Arguments.of("Estructuras de control 반복 (Ciclos)", "Repetición de instrucciones.", DOCUMENT),
                Arguments.of("Ciclos", "La repetición 반복 ejecuta instrucciones varias veces.", DOCUMENT),
                Arguments.of("Tema " + Character.toString(0x20000), null, DOCUMENT),
                Arguments.of("반복", null, "123 + ∞"));
    }

    @ParameterizedTest
    @MethodSource("unrelatedScripts")
    void rejectsScriptsAbsentFromTheDocumentAndCatalog(String name, String description, String document) {
        assertThatThrownBy(() -> validate(name, description, document, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("escritura ausente");
    }

    static Stream<Arguments> validContext() {
        return Stream.of(
                Arguments.of("반복 (Ciclos)", "Repetición de instrucciones.", DOCUMENT + " También 반복.", List.of()),
                Arguments.of("Cálculo λ", "Variables como α y β.", "El cálculo λ y la conversión α.", List.of()),
                Arguments.of("日本語: ひらがな", "Estudio del カタカナ.", DOCUMENT, List.of(
                        new Topic("1", "subject", "日本語", "Práctica de japonés."),
                        new Topic("2", "subject", "Silabarios", "Introducción a ひらがな y カタカナ."))),
                Arguments.of("MVP (Minimum Viable Product), API REST, JavaScript, Node.js e iOS",
                        "Programación: a² + b² = c²; ∑, ∞, ∈ y ∫. Acento descompuesto: a\u0301.", DOCUMENT, List.of()),
                Arguments.of("Tema " + Character.toString(0x20001), null,
                        "Material sobre " + Character.toString(0x20000), List.of()),
                Arguments.of("Variables", null, null, List.of()));
    }

    @ParameterizedTest
    @MethodSource("validContext")
    void acceptsMultilingualContextAndTechnicalTerms(
            String name, String description, String document, List<Topic> catalog) {
        assertThatCode(() -> validate(name, description, document, catalog)).doesNotThrowAnyException();
    }

    private static void validate(String name, String description, String document, List<Topic> catalog) {
        TopicClassificationTextPolicy.validate(List.of(new NewTopicProposal(name, description)), document, catalog);
    }
}
