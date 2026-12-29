package com.archdiagram.llm;

/** Konfiguracja dostawcy LLM ze zmiennych srodowiskowych. */
public record LlmConfig(String apiKey, String modelName, String leadModelName) {

    private static final String DEFAULT_MODEL = "gpt-5.4-mini";

    public static LlmConfig fromEnvironment() {
        return fromEnvironment(System::getenv);
    }

    public static LlmConfig fromEnvironment(java.util.function.Function<String, String> env) {
        String apiKey = env.apply("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                "Brak klucza API - ustaw zmienna srodowiskowa OPENAI_API_KEY przed uruchomieniem agentow.");
        }
        String modelName = env.apply("OPENAI_MODEL");
        modelName = modelName == null || modelName.isBlank() ? DEFAULT_MODEL : modelName;
        String leadModelName = env.apply("OPENAI_LEAD_MODEL");
        return new LlmConfig(apiKey, modelName, leadModelName == null || leadModelName.isBlank() ? modelName : leadModelName);
    }
}
