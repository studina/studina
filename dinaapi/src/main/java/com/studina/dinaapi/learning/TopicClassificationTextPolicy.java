package com.studina.dinaapi.learning;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Evita que el clasificador agregue escrituras ajenas al documento y al catálogo. */
final class TopicClassificationTextPolicy {

    private TopicClassificationTextPolicy() {
    }

    static void validate(List<NewTopicProposal> proposals, String documentText, List<Topic> catalog) {
        Set<Character.UnicodeScript> allowedScripts = EnumSet.of(
                Character.UnicodeScript.LATIN,
                Character.UnicodeScript.COMMON,
                Character.UnicodeScript.INHERITED);
        collectScripts(documentText, allowedScripts);
        for (Topic topic : catalog) {
            collectScripts(topic.name(), allowedScripts);
            collectScripts(topic.description(), allowedScripts);
        }

        for (NewTopicProposal proposal : proposals) {
            if (proposal == null) {
                throw new IllegalArgumentException("La IA propuso un tema vacío");
            }
            validateText(proposal.name(), allowedScripts);
            validateText(proposal.description(), allowedScripts);
        }
    }

    private static void collectScripts(String text, Set<Character.UnicodeScript> scripts) {
        if (text != null) {
            text.codePoints()
                    .filter(Character::isLetter)
                    .mapToObj(Character.UnicodeScript::of)
                    .forEach(scripts::add);
        }
    }

    private static void validateText(String text, Set<Character.UnicodeScript> allowedScripts) {
        if (text != null && text.codePoints()
                .filter(Character::isLetter)
                .mapToObj(Character.UnicodeScript::of)
                .anyMatch(script -> !allowedScripts.contains(script))) {
            throw new IllegalArgumentException(
                    "La IA propuso texto con una escritura ausente del documento y del catálogo");
        }
    }
}
