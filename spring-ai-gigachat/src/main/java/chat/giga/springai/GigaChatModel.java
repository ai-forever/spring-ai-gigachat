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

import static chat.giga.springai.api.chat.GigaChatApi.X_REQUEST_ID;

import chat.giga.springai.api.GigaChatInternalProperties;
import chat.giga.springai.api.chat.GigaChatApi;
import chat.giga.springai.api.chat.completion.CompletionRequest;
import chat.giga.springai.api.chat.completion.CompletionResponse;
import chat.giga.springai.api.chat.file.UploadFileResponse;
import chat.giga.springai.api.chat.models.ModelDescription;
import chat.giga.springai.api.chat.models.ModelsResponse;
import chat.giga.springai.api.chat.param.FunctionCallParam;
import chat.giga.springai.image.GigaChatImageExtractorUtil;
import chat.giga.springai.support.GigaRetryTemplate;
import chat.giga.springai.tool.definition.GigaToolDefinition;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationConvention;
import org.springframework.ai.chat.observation.ChatModelObservationDocumentation;
import org.springframework.ai.chat.observation.DefaultChatModelObservationConvention;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.ai.support.UsageCalculator;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import reactor.core.publisher.Flux;

@Slf4j
public class GigaChatModel implements ChatModel {
    public static final String DEFAULT_MODEL_NAME = GigaChatApi.ChatModel.GIGA_CHAT_2.getName();
    public static final ChatModelObservationConvention DEFAULT_OBSERVATION_CONVENTION =
            new DefaultChatModelObservationConvention();
    public static final String INTERNAL_CONVERSATION_HISTORY = "GigaChatInternalConversationHistory";
    public static final String UPLOADED_MEDIA_IDS = "GigaChatUploadedMediaIds";
    public static final String ASSISTANT_MEDIA_IDS = "GigaChatAssistantMediaIds";
    public static final ToolCallingManager DEFAULT_TOOL_CALLING_MANAGER =
            ToolCallingManager.builder().build();
    // GigaChat всегда возвращает изображения только в формате JPEG
    public static final MimeType GIGA_CHAT_IMAGE_MIME_TYPE = MimeTypeUtils.IMAGE_JPEG;

    /**
     * The lower-level API for the GigaChat service.
     */
    private final GigaChatApi gigaChatApi;

    /**
     * The default options used for the chat completion requests.
     */
    private final GigaChatOptions defaultOptions;

    /**
     * The retry template used to retry the GigaChat API calls. Wrapped in {@link GigaRetryTemplate}
     * to preserve original exception types on {@code RetryException} unwrapping.
     */
    private final GigaRetryTemplate retryTemplate;

    /**
     * The observation registry used for instrumentation.
     */
    private final ObservationRegistry observationRegistry;

    private final ToolCallingManager toolCallingManager;

    private final GigaChatInternalProperties internalProperties;

    /**
     * Conventions to use for generating observations.
     */
    @Setter
    private ChatModelObservationConvention observationConvention = DEFAULT_OBSERVATION_CONVENTION;

    public GigaChatModel(
            GigaChatApi gigaChatApi,
            GigaChatOptions defaultOptions,
            ToolCallingManager toolCallingManager,
            RetryTemplate retryTemplate,
            ObservationRegistry observationRegistry,
            GigaChatInternalProperties internalProperties) {
        Assert.notNull(gigaChatApi, "gigaChatApi cannot be null");
        Assert.notNull(defaultOptions, "defaultOptions cannot be null");
        Assert.notNull(toolCallingManager, "toolCallingManager cannot be null");
        Assert.notNull(retryTemplate, "retryTemplate cannot be null");
        Assert.notNull(observationRegistry, "observationRegistry cannot be null");
        Assert.notNull(internalProperties, "internalProperties must not be null");
        this.gigaChatApi = gigaChatApi;
        this.defaultOptions = defaultOptions;
        this.toolCallingManager = toolCallingManager;
        this.retryTemplate = new GigaRetryTemplate(retryTemplate);
        this.observationRegistry = observationRegistry;
        this.internalProperties = internalProperties;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        // Before moving any further, build the final request Prompt,
        // merging runtime and default options.
        Prompt requestPrompt = buildRequestPrompt(prompt);
        return this.internalCall(requestPrompt, null);
    }

    public ChatResponse internalCall(Prompt prompt, ChatResponse previousChatResponse) {
        CompletionRequest request = createRequest(prompt, false);

        ChatModelObservationContext observationContext = ChatModelObservationContext.builder()
                .prompt(prompt)
                .provider(GigaChatApi.PROVIDER_NAME)
                .build();

        ChatResponse response = ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
                .observation(
                        this.observationConvention,
                        DEFAULT_OBSERVATION_CONVENTION,
                        () -> observationContext,
                        this.observationRegistry)
                .observe(() -> {
                    ResponseEntity<CompletionResponse> completionEntity = this.retryTemplate.execute(
                            () -> this.gigaChatApi.chatCompletionEntity(request, buildHeaders(prompt.getOptions())));

                    CompletionResponse completionResponse = completionEntity.getBody();

                    if (completionResponse == null) {
                        log.warn("No chat completion returned for prompt: {}", prompt);
                        return new ChatResponse(List.of());
                    }

                    completionResponse.setId(completionEntity.getHeaders().getFirst(X_REQUEST_ID));

                    Usage currentChatResponseUsage = buildUsage(completionResponse.getUsage());
                    Usage accumulatedUsage =
                            UsageCalculator.getCumulativeUsage(currentChatResponseUsage, previousChatResponse);

                    ChatResponse chatResponse = toChatResponse(completionResponse, accumulatedUsage, false);
                    observationContext.setResponse(chatResponse);

                    return chatResponse;
                });

        return buildChatResponseWithCustomMetadata(prompt, response);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        // Before moving any further, build the final request Prompt,
        // merging runtime and default options.
        Prompt requestPrompt = buildRequestPrompt(prompt);
        Flux<ChatResponse> chatResponseFlux = this.internalStream(requestPrompt, null);
        if (log.isDebugEnabled()) {
            chatResponseFlux = chatResponseFlux.log();
        }
        return chatResponseFlux;
    }

    public Flux<ChatResponse> internalStream(Prompt prompt, ChatResponse previousChatResponse) {
        return Flux.deferContextual(contextView -> {
            CompletionRequest request = createRequest(prompt, true);

            ChatModelObservationContext observationContext = ChatModelObservationContext.builder()
                    .prompt(prompt)
                    .provider(GigaChatApi.PROVIDER_NAME)
                    // ядро эмитит gen_ai.request.stream только при streaming=true — паритет с AnthropicChatModel
                    .streaming(true)
                    .build();

            Observation observation = ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
                    .observation(
                            this.observationConvention,
                            DEFAULT_OBSERVATION_CONVENTION,
                            () -> observationContext,
                            this.observationRegistry)
                    .parentObservation(contextView.getOrDefault(ObservationThreadLocalAccessor.KEY, null))
                    .start();

            Flux<CompletionResponse> response = this.retryTemplate.execute(
                    () -> this.gigaChatApi.chatCompletionStream(request, buildHeaders(prompt.getOptions())));

            Flux<ChatResponse> chatResponseFlux = response.switchMap(completionResponse -> {
                        if (completionResponse == null) {
                            log.warn("No chat completion returned for prompt: {}", prompt);
                            return Flux.just(new ChatResponse(List.of()));
                        }
                        Usage currentChatResponseUsage = buildUsage(completionResponse.getUsage());
                        Usage accumulatedUsage =
                                UsageCalculator.getCumulativeUsage(currentChatResponseUsage, previousChatResponse);

                        ChatResponse chatResponse = toChatResponse(completionResponse, accumulatedUsage, true);

                        return Flux.just(buildChatResponseWithCustomMetadata(prompt, chatResponse));
                    })
                    .doOnError(observation::error)
                    .doFinally(s -> observation.stop())
                    .contextWrite(ctx -> ctx.put(ObservationThreadLocalAccessor.KEY, observation));

            return new MessageAggregator().aggregate(chatResponseFlux, observationContext::setResponse);
        });
    }

    @SuppressWarnings("DataFlowIssue")
    public List<ModelDescription> models() {
        ResponseEntity<ModelsResponse> response = gigaChatApi.models();
        ModelsResponse body = response.getBody();
        if (body == null) {
            return List.of();
        }
        return body.getData();
    }

    /**
     * Строит итоговый {@link Prompt} запроса.
     *
     * <p>Сливает runtime-опции поверх default-опций модели тем же механизмом, что и ChatClient в
     * Spring AI 2.0 ({@code defaults.mutate().combineWith(runtime.mutate())}, см.
     * {@code DefaultChatClientUtils}). Это даёт две гарантии, которые ожидает контракт {@code ChatModel}
     * и реализуют стартеры Mistral/OpenAI:
     * <ul>
     *   <li>при частичных runtime-опциях незаданные поля берутся из default-опций модели
     *       (иначе, например, {@code model} ушёл бы в запрос как {@code null});</li>
     *   <li>принимаются переносимые {@link ChatOptions} (не только {@link GigaChatOptions}) без
     *       {@code ClassCastException} — {@code combineWith} работает с любым {@code ChatOptions.Builder}.</li>
     * </ul>
     * Через ChatClient слияние идемпотентно (опции уже полные). Дополнительно загружаем медиа через
     * {@link #uploadMedia(List)}: иначе у media без id не проставится идентификатор и
     * {@link #createRequest(Prompt, boolean)} упадёт на {@code UUID.fromString(null)}.
     */
    private Prompt buildRequestPrompt(Prompt prompt) {
        ChatOptions promptOptions = prompt.getOptions();
        GigaChatOptions requestOptions;
        if (promptOptions == null) {
            requestOptions = this.defaultOptions;
        } else {
            requestOptions = this.defaultOptions
                    .mutate()
                    .combineWith(promptOptions.mutate())
                    .build();
        }
        return new Prompt(uploadMedia(prompt.getInstructions()), requestOptions);
    }

    private CompletionRequest createRequest(Prompt prompt, boolean stream) {
        List<CompletionRequest.Message> messages = prompt.getInstructions().stream()
                .map(message -> {
                    if (message instanceof UserMessage userMessage) {
                        if (!CollectionUtils.isEmpty(userMessage.getMedia())) {
                            List<UUID> filesIds = userMessage.getMedia().stream()
                                    .map(media -> {
                                        String mediaId = media.getId();
                                        if (mediaId == null) {
                                            throw new IllegalArgumentException("Media id must not be null");
                                        }
                                        return UUID.fromString(mediaId);
                                    })
                                    .toList();

                            return List.of(new CompletionRequest.Message(
                                    CompletionRequest.Role.user, userMessage.getText(), filesIds));
                        }
                        return List.of(
                                new CompletionRequest.Message(CompletionRequest.Role.user, userMessage.getText()));
                    } else if (message instanceof SystemMessage systemMessage) {
                        return List.of(
                                new CompletionRequest.Message(CompletionRequest.Role.system, systemMessage.getText()));
                    } else if (message instanceof AssistantMessage assistantMessage) {
                        CompletionRequest.Message.MessageBuilder messageBuilder = CompletionRequest.Message.builder()
                                .role(CompletionRequest.Role.assistant)
                                .content(assistantMessage.getText());
                        if (!CollectionUtils.isEmpty(assistantMessage.getToolCalls())) {
                            if (assistantMessage.getToolCalls().size() > 1) {
                                log.warn(
                                        "Too many function calls, only first one used: {}",
                                        assistantMessage.getToolCalls());
                            }
                            AssistantMessage.ToolCall toolCall =
                                    assistantMessage.getToolCalls().get(0);
                            messageBuilder
                                    .functionsStateId(toolCall.id())
                                    .functionCall(new CompletionResponse.FunctionCall()
                                            .setName(toolCall.name())
                                            .setArguments(toolCall.arguments()));
                        } else if (message.getMetadata().containsKey("functions_state_id")) {
                            messageBuilder.functionsStateId(
                                    (String) message.getMetadata().get("functions_state_id"));
                        }
                        return List.of(messageBuilder.build());
                    } else if (message instanceof ToolResponseMessage toolResponseMessage) {
                        // по идее для гигачата тут всегда должен быть только один результат вызова функции
                        return toolResponseMessage.getResponses().stream()
                                .map(toolResponse -> CompletionRequest.Message.builder()
                                        .role(CompletionRequest.Role.function)
                                        .content(toolResponse.responseData())
                                        .name(toolResponse.name())
                                        .build())
                                .toList();
                    } else {
                        throw new IllegalStateException("Unexpected message type: " + message);
                    }
                })
                .flatMap(List::stream)
                .collect(Collectors.toList());

        makeSystemPromptMessageFirst(messages);

        var request =
                CompletionRequest.builder().messages(messages).stream(stream).build();

        GigaChatOptions requestOptions = (GigaChatOptions) prompt.getOptions();
        request = applyOptions(request, requestOptions);

        // Add the tool definitions to the request's tools parameter.
        List<ToolDefinition> toolDefinitions =
                requestOptions != null ? this.toolCallingManager.resolveToolDefinitions(requestOptions) : List.of();

        request.setFunctionCall(getFunctionCall(requestOptions, toolDefinitions));
        // Add the enabled functions definitions to the request's tools parameter.
        if (!CollectionUtils.isEmpty(toolDefinitions)) {
            request.setFunctions(this.getFunctionDescriptions(toolDefinitions));
        }
        return request;
    }

    CompletionRequest applyOptions(CompletionRequest request, @Nullable GigaChatOptions options) {

        if (options == null) {
            return request;
        }

        request.setModel(options.getModel());
        request.setTemperature(options.getTemperature());
        request.setTopP(options.getTopP());
        request.setMaxTokens(options.getMaxTokens());
        request.setRepetitionPenalty(options.getRepetitionPenalty());
        request.setUpdateInterval(options.getUpdateInterval());
        request.setResponseFormat(options.getResponseFormat());
        request.setProfanityCheck(options.getProfanityCheck());

        return request;
    }

    /**
     * Загружает медиа файлы, если они переданы в UserMessage, и проставляет к ним id.
     * @param messages - исходные сообщения
     * @return - обновленные сообщения с проставленными id для media
     */
    private List<Message> uploadMedia(List<Message> messages) {
        return messages.stream()
                .map(message -> {
                    if (message instanceof UserMessage userMessage) {
                        return buildUserMessageWithUploadedMedia(userMessage);
                    } else {
                        return message;
                    }
                })
                .toList();
    }

    private UserMessage buildUserMessageWithUploadedMedia(UserMessage userMessage) {
        List<Media> mediaList = userMessage.getMedia();

        // Если нет медиа, то ничего не меняем
        if (CollectionUtils.isEmpty(mediaList)) {
            return userMessage;
        }
        var mediaWithIds = mediaList.stream().map(this::uploadMediaAndSetId).toList();
        return UserMessage.builder()
                .text(userMessage.getText())
                .metadata(userMessage.getMetadata())
                .media(mediaWithIds)
                .build();
    }

    // Загрузка файла в GigaChat, если у media нет id.
    private Media uploadMediaAndSetId(Media media) {
        // если id указан - значит файл уже загружен и можно возвращать media как есть
        if (media.getId() != null) {
            return media;
        }
        // иначе загружаем файл и получаем его id
        ResponseEntity<UploadFileResponse> response = gigaChatApi.uploadFile(media);
        UploadFileResponse body = response.getBody();
        if (body == null) {
            throw new IllegalStateException("GigaChat returned empty file upload response");
        }
        String mediaId = body.id().toString();

        var builder = Media.builder().id(mediaId).name(media.getName()).mimeType(media.getMimeType());
        Object data = media.getData();
        if (data instanceof byte[] bytes) {
            builder.data(bytes);
        } else if (data instanceof String str) {
            builder.data(str);
        } else if (data instanceof URI uri) {
            builder.data(uri);
        } else if (data instanceof URL url) {
            builder.data(url);
        } else if (data instanceof Resource resource) {
            builder.data(resource);
        } else {
            throw new IllegalArgumentException("Unsupported media data type: "
                    + (data == null ? null : data.getClass().getName()));
        }
        return builder.build();
    }

    private @Nullable Object getFunctionCall(
            @Nullable GigaChatOptions requestOptions, List<ToolDefinition> toolDefinitions) {
        if (requestOptions == null) {
            return null;
        }
        var callMode = requestOptions.getFunctionCallMode();

        if (callMode == GigaChatOptions.FunctionCallMode.CUSTOM_FUNCTION) {
            FunctionCallParam functionCallParam = requestOptions.getFunctionCallParam();
            if (functionCallParam != null) {
                var functionCallName = functionCallParam.getName();

                if (functionCallName != null
                        && toolDefinitions.stream().noneMatch(it -> it.name().equals(functionCallName))) {

                    log.warn("Specified function '{}' not found among available functions", functionCallName);
                }

                return functionCallParam;
            }
        }

        if (callMode == null) {
            if (!CollectionUtils.isEmpty(toolDefinitions)) {
                return GigaChatOptions.FunctionCallMode.AUTO.getValue();
            } else {
                return null;
            }
        }

        return callMode.getValue();
    }

    private List<CompletionRequest.FunctionDescription> getFunctionDescriptions(List<ToolDefinition> toolDefinitions) {
        return toolDefinitions.stream()
                .map(toolDefinition -> {
                    if (toolDefinition instanceof GigaToolDefinition gigaToolDefinition) {
                        // При отсутствии примеров отдаём null, а не пустой список: иначе из-за @JsonInclude(NON_NULL)
                        // в теле запроса всё равно появлялось бы "few_shot_examples": [].
                        List<CompletionRequest.FewShotExample> fewShotExamples =
                                CollectionUtils.isEmpty(gigaToolDefinition.fewShotExamples())
                                        ? null
                                        : gigaToolDefinition.fewShotExamples().stream()
                                                .map(fewShotExample -> new CompletionRequest.FewShotExample(
                                                        fewShotExample.getRequest(), fewShotExample.getParams()))
                                                .toList();
                        return new CompletionRequest.FunctionDescription(
                                gigaToolDefinition.name(),
                                gigaToolDefinition.description(),
                                gigaToolDefinition.inputSchema(),
                                fewShotExamples,
                                gigaToolDefinition.outputSchema());
                    } else {
                        return new CompletionRequest.FunctionDescription(
                                toolDefinition.name(),
                                toolDefinition.description(),
                                toolDefinition.inputSchema(),
                                null,
                                null);
                    }
                })
                .toList();
    }

    private ChatResponse toChatResponse(CompletionResponse completionResponse, Usage usage, boolean streaming) {
        List<Generation> generations = completionResponse.getChoices().stream()
                .map(choice -> buildGeneration(completionResponse.getId(), choice, streaming))
                .toList();
        return new ChatResponse(generations, from(completionResponse, usage));
    }

    private Generation buildGeneration(String id, CompletionResponse.Choice choice, boolean streaming) {
        CompletionResponse.MessagesRes message = streaming ? choice.getDelta() : choice.getMessage();
        String finishReason = choice.getFinishReason() != null ? choice.getFinishReason() : "";
        String functionsStateId = message.getFunctionsStateId();
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("id", id);
        metadata.put("index", choice.getIndex());
        metadata.put("role", message.getRole() != null ? message.getRole().name() : "");
        metadata.put("finishReason", finishReason);
        if (functionsStateId != null) {
            metadata.put("functions_state_id", functionsStateId);
        }
        // reasoning-модели GigaChat возвращают цепочку рассуждений отдельным полем — пробрасываем в метаданные
        if (message.getReasoningContent() != null) {
            metadata.put("reasoningContent", message.getReasoningContent());
        }
        List<AssistantMessage.ToolCall> toolCalls;
        if (CompletionResponse.FinishReason.FUNCTION_CALL.equals(finishReason)) {
            AssistantMessage.ToolCall toolCall = new AssistantMessage.ToolCall(
                    functionsStateId,
                    "function",
                    message.getFunctionCall().getName(),
                    message.getFunctionCall().getArguments());
            toolCalls = List.of(toolCall);
        } else {
            toolCalls = List.of();
        }
        List<Media> medias = streaming ? List.of() : extractImageMediaFromTextContent(message.getContent());

        var assistantMessage = AssistantMessage.builder()
                .content(message.getContent())
                .toolCalls(toolCalls)
                .properties(Collections.unmodifiableMap(metadata))
                .media(medias)
                .build();

        var generationMetadataBuilder = ChatGenerationMetadata.builder().finishReason(choice.getFinishReason());

        if (!medias.isEmpty()) {
            generationMetadataBuilder.metadata(
                    ASSISTANT_MEDIA_IDS, medias.stream().map(Media::getId).toList());
        }

        return new Generation(assistantMessage, generationMetadataBuilder.build());
    }

    private List<Media> extractImageMediaFromTextContent(@Nullable String content) {
        List<Media> media = new ArrayList<>();

        if (content != null) {
            for (String fileId : GigaChatImageExtractorUtil.extract(content)) {
                byte[] imageBytes = gigaChatApi.downloadFile(fileId);

                if (imageBytes == null) {
                    throw new IllegalStateException("Failed to download image for fileId: " + fileId);
                }

                media.add(Media.builder()
                        .id(fileId)
                        .mimeType(GIGA_CHAT_IMAGE_MIME_TYPE)
                        .data(new ByteArrayResource(imageBytes))
                        .build());
            }
        }

        return media;
    }

    private ChatResponse buildChatResponseWithCustomMetadata(Prompt prompt, ChatResponse originalResponse) {
        // метаданные заполняем идемпотентно: если они уже проставлены — возвращаем ответ как есть
        if (originalResponse.getMetadata().containsKey(INTERNAL_CONVERSATION_HISTORY)) {
            return originalResponse;
        }

        List<Message> messages = prompt.getInstructions();

        // ищем индекс последнего пользовательского/системного сообщения, т.к. здесь могут быть сообщения из ChatMemory
        int lastUserOrSystemMessageIndex = getIndexOfLastUserOrSystemMessage(messages);

        // Должен включать только AssistantMessage и ToolResponseMessage,
        // т.е. внутренние сообщения от GigaChat с параметрами вызова функции, а результаты вызова функций
        var internalConversationHistory =
                new ArrayList<>(messages.subList(lastUserOrSystemMessageIndex + 1, messages.size()));
        var chatResponseBuilder = ChatResponse.builder()
                .from(originalResponse)
                .metadata(INTERNAL_CONVERSATION_HISTORY, internalConversationHistory);

        // добавляем в метаданные ID загруженных медиа файлов
        // предполагается, что медиа файлы только в пользовательскоих сообщениях
        UserMessage lastUserMessage = getLastUserMessage(messages);
        if (lastUserMessage != null && !CollectionUtils.isEmpty(lastUserMessage.getMedia())) {
            chatResponseBuilder.metadata(
                    UPLOADED_MEDIA_IDS,
                    lastUserMessage.getMedia().stream().map(Media::getId).toList());
        }

        return chatResponseBuilder.build();
    }

    // Возвращает индекс последнего пользовательского или системного сообщения, или -1, если их нет
    private int getIndexOfLastUserOrSystemMessage(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage || messages.get(i) instanceof SystemMessage) {
                return i;
            }
        }
        return -1;
    }

    // Возвращает последнее пользовательское сообщение, или null, если их нет
    private @Nullable UserMessage getLastUserMessage(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage msg) {
                return msg;
            }
        }
        return null;
    }

    private ChatResponseMetadata from(CompletionResponse completionResponse, Usage usage) {
        return from(completionResponse, usage, Map.of());
    }

    private ChatResponseMetadata from(
            CompletionResponse completionResponse, Usage usage, Map<String, Object> metadata) {
        Assert.notNull(completionResponse, "GigaChat CompletionResponse must not be null");
        return ChatResponseMetadata.builder()
                .id(completionResponse.getId())
                .model(completionResponse.getModel())
                .usage(usage)
                .keyValue("created", completionResponse.getCreated())
                .keyValue("object", completionResponse.getObject())
                .metadata(metadata)
                .build();
    }

    @Override
    public ChatOptions getOptions() {
        return this.defaultOptions;
    }

    private Usage buildUsage(CompletionResponse.Usage usage) {
        return usage != null ? this.getDefaultUsage(usage) : new EmptyUsage();
    }

    private DefaultUsage getDefaultUsage(CompletionResponse.Usage usage) {
        // precached_prompt_tokens -> cacheReadInputTokens; cacheWrite = null, т.к. GigaChat
        // не отдаёт счётчик записи в кэш
        Integer precached = usage.getPrecachedPromptTokens();
        Long cacheRead = precached != null ? precached.longValue() : null;
        return new DefaultUsage(
                usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens(), usage, cacheRead, null);
    }

    // Ставит сообщение с системным промптом на первое место в списке сообщений (Из-за требований GigaChat API)
    // удалить когда исправят на стороне GigaChat
    private void makeSystemPromptMessageFirst(List<CompletionRequest.Message> messages) {
        if (messages.size() < 2) return;
        long systemMessageCount = messages.stream()
                .filter(it -> it.getRole() == CompletionRequest.Role.system)
                .count();
        if (systemMessageCount > 1) throw new IllegalStateException("System prompt message must be the only one");

        if (!internalProperties.isMakeSystemPromptFirstMessageInMemory()) return;

        for (int i = 0; i < messages.size(); i++) {
            CompletionRequest.Message currentMessage = messages.get(i);
            if (i == 0 && currentMessage.getRole() == CompletionRequest.Role.system) return;
            if (currentMessage.getRole() != CompletionRequest.Role.system) continue;

            // Помещаем сообщение с сист. промптом в начало списка сообщений
            messages.remove(i);
            messages.add(0, currentMessage);
            log.info("Sorting has been applied to make the system prompt the first message");
            return;
        }
    }

    private HttpHeaders buildHeaders(@Nullable ChatOptions options) {
        return Optional.ofNullable(options)
                .map(GigaChatOptions.class::cast)
                .map(it -> {
                    HttpHeaders httpHeaders = new HttpHeaders();
                    // getHttpHeaders() теперь @Nullable (по умолчанию null, а не пустая мапа).
                    // set, а не add: источник — Map<String,String> (один ключ = одно значение), а HttpHeaders
                    // регистронезависим; set даёт last-wins при коллизии регистра вместо склейки "a,b".
                    if (it.getHttpHeaders() != null) {
                        it.getHttpHeaders().forEach(httpHeaders::set);
                    }
                    return httpHeaders;
                })
                .orElseGet(HttpHeaders::new);
    }

    public static GigaChatModel.Builder builder() {
        return new GigaChatModel.Builder();
    }

    public static class Builder {

        private GigaChatApi gigaChatApi;

        private GigaChatOptions defaultOptions = GigaChatOptions.builder()
                .model(GigaChatModel.DEFAULT_MODEL_NAME)
                .build();

        private ToolCallingManager toolCallingManager;

        private RetryTemplate retryTemplate = RetryUtils.DEFAULT_RETRY_TEMPLATE;

        private ObservationRegistry observationRegistry = ObservationRegistry.NOOP;

        private GigaChatInternalProperties internalProperties;

        private Builder() {}

        public GigaChatModel.Builder gigaChatApi(GigaChatApi gigaChatApi) {
            this.gigaChatApi = gigaChatApi;
            return this;
        }

        public GigaChatModel.Builder defaultOptions(GigaChatOptions defaultOptions) {
            this.defaultOptions = defaultOptions;
            return this;
        }

        public GigaChatModel.Builder toolCallingManager(ToolCallingManager toolCallingManager) {
            this.toolCallingManager = toolCallingManager;
            return this;
        }

        public GigaChatModel.Builder retryTemplate(RetryTemplate retryTemplate) {
            this.retryTemplate = retryTemplate;
            return this;
        }

        public GigaChatModel.Builder observationRegistry(ObservationRegistry observationRegistry) {
            this.observationRegistry = observationRegistry;
            return this;
        }

        public GigaChatModel.Builder internalProperties(GigaChatInternalProperties internalProperties) {
            this.internalProperties = internalProperties;
            return this;
        }

        public GigaChatModel build() {
            return new GigaChatModel(
                    gigaChatApi,
                    defaultOptions,
                    Objects.requireNonNullElse(toolCallingManager, DEFAULT_TOOL_CALLING_MANAGER),
                    retryTemplate,
                    observationRegistry,
                    internalProperties);
        }
    }
}
