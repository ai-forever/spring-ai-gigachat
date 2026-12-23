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

package chat.giga.springai.api.chat;

import static chat.giga.springai.GigaChatModel.DEFAULT_MODEL_NAME;
import static chat.giga.springai.GigaChatTestClient.api;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import chat.giga.springai.api.chat.completion.CompletionRequest;
import chat.giga.springai.api.chat.completion.CompletionResponse;
import chat.giga.springai.api.chat.models.ModelsResponse;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

@Slf4j
public class GigaChatApiIT {
    @Test
    @DisplayName("Тест проверяет корректное получение списка моделей")
    void modelsTest() {
        final ResponseEntity<ModelsResponse> response = api().models();

        assertThat(response.getStatusCode().value(), is(200));
        assertThat(response.getBody(), is(not(nullValue())));
        assertThat(response.getBody().getData(), is(not(nullValue())));
        assertThat(response.getBody().getData(), is(not(empty())));
        assertThat(response.getBody().getData(), everyItem(hasProperty("id")));
    }

    @Test
    @DisplayName("Авторизация и проверка /chat/completions")
    void authAndChatTest() {
        final CompletionRequest chatRequest = CompletionRequest.builder()
                .model(DEFAULT_MODEL_NAME)
                .messages(List.of(CompletionRequest.Message.builder()
                        .role(CompletionRequest.Role.user)
                        .content("Расскажи, как дела?")
                        .build()))
                .build();

        final ResponseEntity<CompletionResponse> response = api().chatCompletionEntity(chatRequest);

        assertThat(response.getStatusCode().value(), is(200));
        assertThat(response.getBody(), is(not(nullValue())));
        assertThat(response.getBody().getChoices(), is(not(nullValue())));
        assertThat(response.getBody().getChoices(), is(not(empty())));
        assertThat(response.getBody().getChoices().get(0), is(not(nullValue())));
        assertThat(response.getBody().getChoices().get(0).getMessage(), is(not(nullValue())));
        assertThat(response.getBody().getChoices().get(0).getMessage().getContent(), is(not(emptyOrNullString())));

        log.info(
                "Model sync response: {}",
                response.getBody().getChoices().get(0).getMessage().getContent());

        final CompletionRequest asyncChatRequest = CompletionRequest.builder().model(DEFAULT_MODEL_NAME).stream(true)
                .messages(List.of(CompletionRequest.Message.builder()
                        .role(CompletionRequest.Role.user)
                        .content("Расскажи, как дела?")
                        .build()))
                .build();

        final List<CompletionResponse> streamedResponse =
                api().chatCompletionStream(asyncChatRequest).collectList().block();

        assertThat(streamedResponse, is(not(nullValue())));
        assertThat(streamedResponse, is(not(empty())));
        assertThat(streamedResponse.get(0).getChoices(), is(not(nullValue())));
        assertThat(streamedResponse.get(0).getChoices(), is(not(empty())));

        log.info("Model async response");
        streamedResponse.forEach(x -> log.info("Chunk {}", x));
    }
}
