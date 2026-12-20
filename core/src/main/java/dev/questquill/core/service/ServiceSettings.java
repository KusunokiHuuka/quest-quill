package dev.questquill.core.service;

import dev.questquill.core.runtime.Accelerator;

/**
 * What {@link TranslatorService} reads from the port's config. Read again on every
 * {@link TranslatorService#translator} call, so a changed setting applies at once.
 */
public interface ServiceSettings {

    /** How translations are made: the mod's own llama-server, or a server the player runs. */
    record Engine(boolean managed, String model, Accelerator accelerator, int gpuLayers, int idleMinutes,
                  int maxConcurrent, Api api, String serverUrl, String serverModel) {
    }

    enum Api {
        /** llama-server's {@code /completion} with the raw PFML3 prompt. */
        LLAMA_SERVER,
        /** {@code /v1/chat/completions} (LM Studio, llama-server {@code --jinja}, ...). */
        OPENAI
    }

    Engine engine();

    /** Japanese only: {@code polite} or {@code plain}. */
    String form();

    /** Item names stay as written in the quest text. */
    boolean keepItemNames(Langs langs);

    boolean translateModNames();
}
