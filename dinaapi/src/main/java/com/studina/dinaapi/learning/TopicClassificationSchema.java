package com.studina.dinaapi.learning;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Limita la clasificación al catálogo de la materia antes de generar la respuesta. */
final class TopicClassificationSchema {

    private TopicClassificationSchema() {
    }

    static Map<String, Object> forCatalog(List<Topic> catalog) {
        Map<String, Object> properties = new LinkedHashMap<>();
        if (!catalog.isEmpty()) {
            List<String> ids = catalog.stream().map(Topic::id).distinct().toList();
            properties.put("existing_topic_ids", Map.of(
                    "type", "array",
                    "maxItems", ids.size(),
                    "items", Map.of("type", "string", "enum", ids)));
        }
        // Un catálogo vacío no tiene IDs seleccionables. Omitir el campo evita un
        // enum vacío (inválido en algunos proveedores) y deja sólo propuestas nuevas.
        properties.put("new_topics", Map.of(
                "type", "array",
                "minItems", catalog.isEmpty() ? 1 : 0,
                "maxItems", 3,
                "items", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "name", Map.of("type", "string", "minLength", 1,
                                        "description", "Nombre en texto plano, en el idioma del pasaje del documento "
                                                + "que sustenta el tema, con la ortografía y capitalización naturales de ese idioma. "
                                                + "No traducir por el idioma de las instrucciones o del catálogo. "
                                                + "Conservar la capitalización convencional de siglas, nombres propios y marcas. "
                                                + "Conservar términos técnicos del material y sus desarrollos originales, "
                                                + "sin introducir alfabetos ajenos al documento o al catálogo. "
                                                + "Ejemplos: Variables y tipos de datos, MVP (Minimum Viable Product), "
                                                + "API REST, JavaScript, Node.js, iOS."),
                                "description", Map.of("type", "string", "description",
                                        "Descripción clara en el idioma del pasaje del documento que sustenta el tema, "
                                                + "el mismo idioma usado en name, incluso si el documento mezcla idiomas, "
                                                + "sin traducir por el idioma de las instrucciones o del catálogo. Conservar nombres propios y "
                                                + "términos técnicos del material, sin introducir alfabetos ajenos "
                                                + "al documento o al catálogo.")),
                        "required", List.of("name", "description"),
                        "additionalProperties", false)));
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.copyOf(properties.keySet()),
                "additionalProperties", false);
    }
}
