package dev.ftbqtranslate.core;

import dev.ftbqtranslate.core.engine.BackendException;
import dev.ftbqtranslate.core.engine.OutputTruncatedException;
import dev.ftbqtranslate.core.engine.GenerationOptions;
import dev.ftbqtranslate.core.engine.TranslationBackend;
import dev.ftbqtranslate.core.prompt.PfmlPrompt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

/** Answers prompts by transforming their input text. Records every prompt. */
final class FakeBackend implements TranslationBackend {
    final List<String> prompts = new ArrayList<>();
    final List<GenerationOptions> options = new ArrayList<>();
    private final List<UnaryOperator<String>> answers;
    private boolean down;
    private boolean truncating;

    /** Each call uses the next answer; the last one repeats. */
    @SafeVarargs
    @SuppressWarnings("varargs")
    FakeBackend(UnaryOperator<String>... answers) {
        this.answers = List.of(answers);
    }

    static FakeBackend identity() {
        return new FakeBackend(UnaryOperator.identity());
    }

    /** Every answer stops at the token limit. */
    static FakeBackend truncating() {
        FakeBackend b = identity();
        b.truncating = true;
        return b;
    }

    FakeBackend down() {
        this.down = true;
        return this;
    }

    @Override
    public synchronized CompletableFuture<String> complete(String prompt, GenerationOptions opts) {
        if (down) {
            return CompletableFuture.failedFuture(new BackendException("down"));
        }
        prompts.add(prompt);
        options.add(opts);
        if (truncating) {
            return CompletableFuture.failedFuture(new OutputTruncatedException("cut"));
        }
        UnaryOperator<String> a = answers.get(Math.min(prompts.size() - 1, answers.size() - 1));
        return CompletableFuture.completedFuture(a.apply(inputOf(prompt)));
    }

    @Override
    public String name() {
        return "fake";
    }

    static String inputOf(String prompt) {
        int tag = prompt.lastIndexOf(PfmlPrompt.TAG + "input");
        int msg = prompt.indexOf(PfmlPrompt.MSG, tag);
        int end = prompt.indexOf(PfmlPrompt.TAG + "output", msg);
        return prompt.substring(msg + PfmlPrompt.MSG.length(), end);
    }

    synchronized int calls() {
        return prompts.size();
    }
}
