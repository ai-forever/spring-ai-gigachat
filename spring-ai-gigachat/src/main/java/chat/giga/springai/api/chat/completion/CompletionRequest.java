/*
 * Copyright 2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package chat.giga.springai.api.chat.completion;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonRawValue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Важно помечать @JsonProperty каждое поле — на этом завязана корректная (де)сериализация запроса.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CompletionRequest {
    @JsonProperty("model")
    private String model;

    @JsonProperty("messages")
    private List<Message> messages;

    @JsonProperty("function_call")
    private Object functionCall;

    @JsonProperty("functions")
    private List<FunctionDescription> functions;

    @JsonProperty("temperature")
    private Double temperature;

    @JsonProperty("top_p")
    private Double topP;

    @Builder.Default
    @JsonProperty("stream")
    private Boolean stream = false;

    @JsonProperty("max_tokens")
    private Integer maxTokens;

    @JsonProperty("repetition_penalty")
    private Double repetitionPenalty;

    @JsonProperty("update_interval")
    private Double updateInterval;

    @JsonProperty("response_format")
    private ResponseFormat responseFormat;

    /**
     * Флаг для включения/отключения цензуры
     * */
    @JsonProperty("profanity_check")
    private Boolean profanityCheck;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Message {
        @JsonProperty("role")
        private Role role;

        @JsonProperty("content")
        private String content;

        /**
         * Id вызванной функции. Только при role = function
         */
        @JsonProperty("functions_state_id")
        private String functionsStateId;

        @JsonProperty("function_call")
        private CompletionResponse.FunctionCall functionCall;

        @JsonProperty("attachments")
        private List<?> attachments;

        /**
         * Название вызванной функции. Только при role = function
         */
        @JsonProperty("name")
        private String name;

        public Message(Role role, String content) {
            this.role = role;
            this.content = content;
        }

        public Message(Role role, String content, List<?> attachments) {
            this.role = role;
            this.content = content;
            this.attachments = attachments;
        }
    }

    /**
     * Описание функции.
     *
     * @param name Название функции.
     * @param description Текстовое описание функции.
     * @param parameters Валидный JSON-объект с набором пар ключ-значение, которые описывают аргументы функции.
     * @param fewShotExamples Валидный JSON-объект с набором пар ключ-значение, которые описывают аргументы функции.
     * @param returnParameters JSON-объект с описанием параметров, которые может вернуть ваша функция.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FunctionDescription(
            @JsonProperty("name") String name,
            @JsonProperty("description") String description,
            @JsonProperty("parameters") @JsonRawValue String parameters,
            @JsonProperty("few_shot_examples") List<FewShotExample> fewShotExamples,
            @JsonProperty("return_parameters") @JsonRawValue String returnParameters) {

        @Override
        public List<FewShotExample> fewShotExamples() {
            return this.fewShotExamples == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(this.fewShotExamples));
        }
    }

    public record FewShotExample(
            @JsonProperty("request") String request,
            @JsonProperty("params") @JsonRawValue String params) {}

    public enum Role {
        system,
        user,
        assistant,
        function
    }
}
