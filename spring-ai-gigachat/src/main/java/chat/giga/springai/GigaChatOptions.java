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

package chat.giga.springai;

import chat.giga.springai.api.chat.GigaChatApi;
import chat.giga.springai.api.chat.completion.ResponseFormat;
import chat.giga.springai.api.chat.param.FunctionCallParam;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.Assert;

@Getter
@ToString
@EqualsAndHashCode
public class GigaChatOptions implements ToolCallingChatOptions, StructuredOutputChatOptions {

    private @Nullable String model;

    private @Nullable Double temperature;

    private @Nullable Double topP;

    private @Nullable Integer maxTokens;

    private @Nullable Double repetitionPenalty;

    private @Nullable Double updateInterval;

    private @Nullable ResponseFormat responseFormat;

    /**
     * Collection of {@link ToolCallback}s to be used for tool calling in the chat
     * completion requests. По умолчанию {@code null} — как в {@code @Nullable}-контракте
     * {@link ToolCallingChatOptions#getToolCallbacks()} и эталонном DefaultToolCallingChatOptions.
     */
    private @Nullable List<ToolCallback> toolCallbacks;

    private @Nullable Map<String, Object> toolContext;

    private @Nullable FunctionCallMode functionCallMode;

    private @Nullable FunctionCallParam functionCallParam;

    /**
     * Флаг для включения/отключения цензуры
     */
    private @Nullable Boolean profanityCheck;

    /**
     * GigaChat-специфичные HTTP-заголовки запроса. Контракт как у родительского {@code toolContext}:
     * {@code @Nullable} (по умолчанию {@code null}, а не пустая мапа) и immutable — build() кладёт
     * {@link Map#copyOf}. Потребители обязаны читать null-safe ({@code GigaChatModel.buildHeaders()},
     * {@link chat.giga.springai.advisor.GigaChatHttpHeadersAdvisor}) и НЕ мутировать результат геттера:
     * чтобы добавить заголовок, строят новые опции через {@code mutate().httpHeaders(...).build()}
     * (так делает и {@link chat.giga.springai.advisor.GigaChatCachingAdvisor}).
     *
     * <p>{@code @ToString.Exclude}: значения заголовков могут содержать секреты (proxy-auth, session,
     * tracing), а {@code GigaChatModel} логирует весь Prompt на пустом ответе — не светим их в логах.
     */
    @ToString.Exclude
    private @Nullable Map<String, String> httpHeaders;

    public @Nullable ResponseFormat getResponseFormat() {
        return this.responseFormat;
    }

    @Override
    public @Nullable String getOutputSchema() {
        return this.responseFormat != null ? this.responseFormat.schema() : null;
    }

    @Nullable
    @Override
    public Double getFrequencyPenalty() {
        // Гигачат не поддерживает данный параметр
        return null;
    }

    @Nullable
    @Override
    public Double getPresencePenalty() {
        // Гигачат не поддерживает данный параметр
        return null;
    }

    @Nullable
    @Override
    public List<String> getStopSequences() {
        // Гигачат не поддерживает данный параметр
        return null;
    }

    // ChatOptions#copy() удалён из интерфейса в Spring AI 2.0 GA, поэтому без @Override.
    // Метод сохранён: используется в fromOptions(...) и как удобный публичный API.
    public GigaChatOptions copy() {
        return mutate().build();
    }

    @Nullable
    @Override
    public Integer getTopK() {
        // Гигачат не поддерживает данный параметр
        return null;
    }

    @Override
    public @Nullable List<ToolCallback> getToolCallbacks() {
        return this.toolCallbacks == null ? null : Collections.unmodifiableList(new ArrayList<>(this.toolCallbacks));
    }

    @Override
    public @Nullable Map<String, Object> getToolContext() {
        return this.toolContext == null ? null : Collections.unmodifiableMap(new HashMap<>(this.toolContext));
    }

    // Явный геттер: класс-уровневый Lombok @Getter не переносит @Nullable на возвращаемый тип под
    // @NullMarked. build() кладёт сюда immutable Map.copyOf — мутировать результат нельзя (см. javadoc поля).
    public @Nullable Map<String, String> getHttpHeaders() {
        return this.httpHeaders;
    }

    @Getter
    @AllArgsConstructor
    public enum FunctionCallMode {
        /** GigaChat не будет вызывать функции. */
        NONE("none"),
        /** В зависимости от содержимого запроса, модель решает сгенерировать сообщение или вызвать функцию. */
        AUTO("auto"),
        /** Все запросы будут вызывать функцию, указанную в functionCallParam. */
        CUSTOM_FUNCTION(null);

        private final String value;
    }

    @Override
    public Builder mutate() {
        return GigaChatOptions.builder()
                .model(this.getModel())
                .temperature(this.getTemperature())
                .topP(this.getTopP())
                .maxTokens(this.getMaxTokens())
                .repetitionPenalty(this.getRepetitionPenalty())
                .updateInterval(this.getUpdateInterval())
                .responseFormat(this.getResponseFormat())
                .toolCallbacks(this.getToolCallbacks())
                .toolContext(this.getToolContext())
                .functionCallMode(this.getFunctionCallMode())
                .functionCallParam(this.getFunctionCallParam())
                .profanityCheck(this.getProfanityCheck())
                .httpHeaders(this.getHttpHeaders());
    }

    public static GigaChatOptions fromOptions(@Nullable GigaChatOptions fromOptions) {
        return fromOptions == null ? GigaChatOptions.builder().build() : fromOptions.copy();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder extends AbstractBuilder<Builder> {}

    protected abstract static class AbstractBuilder<B extends AbstractBuilder<B>>
            extends DefaultToolCallingChatOptions.Builder<B> implements StructuredOutputChatOptions.Builder<B> {

        @Override
        public B clone() {
            AbstractBuilder<B> copy = super.clone();

            copy.repetitionPenalty = this.repetitionPenalty;
            copy.updateInterval = this.updateInterval;
            copy.responseFormat = this.responseFormat;
            copy.functionCallMode = this.functionCallMode;
            copy.functionCallParam = this.functionCallParam;
            copy.profanityCheck = this.profanityCheck;
            copy.httpHeaders = this.httpHeaders == null ? null : new HashMap<>(this.httpHeaders);

            return (B) copy;
        }

        private @Nullable Double repetitionPenalty;

        private @Nullable Double updateInterval;

        private @Nullable ResponseFormat responseFormat;

        private @Nullable FunctionCallMode functionCallMode;

        private @Nullable FunctionCallParam functionCallParam;

        private @Nullable Boolean profanityCheck;

        private @Nullable Map<String, String> httpHeaders;

        public B responseFormat(@Nullable ResponseFormat responseFormat) {
            this.responseFormat = responseFormat;
            return self();
        }

        /**
         * Sets a native JSON schema with strict mode enabled, or clears the format when null.
         * Use an object with named, required properties; root lists and maps are not supported
         * by native structured output. See {@link ResponseFormat} for schema limitations.
         */
        @Override
        public B outputSchema(@Nullable String outputSchema) {
            return responseFormat(
                    outputSchema == null
                            ? null
                            : ResponseFormat.builder()
                                    .type(ResponseFormat.Type.JSON_SCHEMA)
                                    .schema(outputSchema)
                                    .strict(true)
                                    .build());
        }

        public B model(GigaChatApi.ChatModel model) {
            if (model != null) {
                this.model(model.getName());
            } else {
                this.model((String) null);
            }
            return self();
        }

        public B temperature(@Nullable Double temperature) {
            this.temperature = temperature;
            return self();
        }

        public B topP(@Nullable Double topP) {
            this.topP = topP;
            return self();
        }

        public B maxTokens(@Nullable Integer maxTokens) {
            this.maxTokens = maxTokens;
            return self();
        }

        public B repetitionPenalty(@Nullable Double repetitionPenalty) {
            this.repetitionPenalty = repetitionPenalty;
            return self();
        }

        public B updateInterval(@Nullable Double updateInterval) {
            this.updateInterval = updateInterval;
            return self();
        }

        public B functionCallMode(@Nullable FunctionCallMode functionCallMode) {
            this.functionCallMode = functionCallMode;
            return self();
        }

        public B functionCallParam(@Nullable FunctionCallParam functionCallParam) {
            this.functionCallParam = functionCallParam;
            return self();
        }

        public B profanityCheck(@Nullable Boolean profanityCheck) {
            this.profanityCheck = profanityCheck;
            return self();
        }

        public B httpHeaders(@Nullable Map<String, String> httpHeaders) {
            // merge-семантика как у родительского toolContext(Map): putAll, а не replace; null сбрасывает.
            if (httpHeaders != null) {
                if (this.httpHeaders == null) {
                    this.httpHeaders = new HashMap<>();
                }
                this.httpHeaders.putAll(httpHeaders);
            } else {
                this.httpHeaders = null;
            }
            return self();
        }

        public B httpHeaders(String key, String value) {
            Assert.hasText(key, "key cannot be null or empty");
            Assert.notNull(value, "value cannot be null");
            if (this.httpHeaders == null) {
                this.httpHeaders = new HashMap<>();
            }
            this.httpHeaders.put(key, value);
            return self();
        }

        @Override
        @SuppressWarnings("NullAway")
        public GigaChatOptions build() {
            GigaChatOptions options = new GigaChatOptions();

            // AbstractGigaChatOptions fields
            options.model = this.model;
            options.temperature = this.temperature;
            options.topP = this.topP;
            options.maxTokens = this.maxTokens;
            options.repetitionPenalty = this.repetitionPenalty;
            options.updateInterval = this.updateInterval;
            options.responseFormat = this.responseFormat;

            // ChatOptions fields: stopSequences/frequencyPenalty/presencePenalty/topK
            // не поддерживаются GigaChat API и намеренно не заполняются (см. геттеры выше).

            // ToolCallingChatOptions fields (в Spring AI 2.0 GA остались только toolCallbacks + toolContext).
            // Геттеры @Nullable по контракту интерфейса — сохраняем null, не коерсим в пустую коллекцию
            // (фреймворк null-safe: DefaultToolCallingManager везде через CollectionUtils.isEmpty()).
            options.toolCallbacks = this.toolCallbacks == null ? null : new ArrayList<>(this.toolCallbacks);
            options.toolContext = this.toolContext == null ? null : new HashMap<>(this.toolContext);

            // GigaChat-specific fields
            options.functionCallMode = this.functionCallMode;
            options.functionCallParam = this.functionCallParam;
            options.profanityCheck = this.profanityCheck;
            options.httpHeaders = this.httpHeaders == null ? null : Map.copyOf(this.httpHeaders);

            return options;
        }

        @Override
        public B combineWith(ChatOptions.Builder<?> other) {
            // Базовые поля (model/temperature/topP/maxTokens) + toolCallbacks/toolContext сливает
            // родительский combineWith. Здесь докидываем только GigaChat-специфичные поля, у которых
            // нет родительской обработки.
            super.combineWith(other);

            if (other instanceof AbstractBuilder<?> that) {
                if (that.repetitionPenalty != null) {
                    this.repetitionPenalty = that.repetitionPenalty;
                }
                if (that.updateInterval != null) {
                    this.updateInterval = that.updateInterval;
                }
                if (that.responseFormat != null) {
                    this.responseFormat = that.responseFormat;
                }
                if (that.functionCallMode != null) {
                    this.functionCallMode = that.functionCallMode;
                }
                if (that.functionCallParam != null) {
                    this.functionCallParam = that.functionCallParam;
                }
                if (that.profanityCheck != null) {
                    this.profanityCheck = that.profanityCheck;
                }
                if (that.httpHeaders != null) {
                    if (this.httpHeaders == null) {
                        this.httpHeaders = new HashMap<>();
                    }
                    this.httpHeaders.putAll(that.httpHeaders);
                }
            } else if (other instanceof StructuredOutputChatOptions.Builder<?> structured) {
                if (structured.build() instanceof StructuredOutputChatOptions options
                        && options.getOutputSchema() != null) {
                    outputSchema(options.getOutputSchema());
                }
            }
            return self();
        }
    }
}
