package dev.questquill.core.runtime;

import java.net.URI;
import java.util.List;
import java.util.Optional;

/** PLaMo 3 Translate GGUF files (Q4_K_M) from Preferred Networks' Hugging Face repositories. */
public final class ModelCatalog {
    public static final String LICENSE_NAME = "PLaMo Community License";
    public static final URI LICENSE_URL = URI.create("https://plamo.preferredai.jp/info/plamo-community-license-en");
    public static final List<String> SIZES = List.of("0.8b", "2b", "8b");

    private ModelCatalog() {
    }

    /** @param size {@code 0.8b}, {@code 2b} or {@code 8b} */
    public static Optional<Artifact> find(String size) {
        return switch (size) {
            case "0.8b" -> Optional.of(model(size, "437115d67f543bcf630eac1cdc0735f8cdee4b2e",
                    "70891ec70dc7ab4205745a38307867c2881b99239f20327927633abfe4bc9ec6", 573126848L));
            case "2b" -> Optional.of(model(size, "784723518cc5a92bdca184a79b4b9934c9543b2d",
                    "1ffd9073afcc70e35ccc942428aa2b73d7aa2b9ea779bf504b775369e0276c13", 1807203040L));
            case "8b" -> Optional.of(model(size, "ac627e5679d01c716bddea731fa310a1b57f1d43",
                    "94e5d3f91b421f7c8900ddaac27b11a19f7441426c954bbb25a2fd60a1640187", 5280445728L));
            default -> Optional.empty();
        };
    }

    /** Model id used in the cache key; matches the file name without extension. */
    public static String modelId(String size) {
        return "plamo-3-translate-" + size + "-Q4_K_M";
    }

    /** Model card page (license, usage). */
    public static URI pageUrl(String size) {
        return URI.create("https://huggingface.co/pfnet/plamo-3-translate-" + size + "-GGUF");
    }

    /** @param revision the repository commit: a file replaced later would not match the pinned hash */
    private static Artifact model(String size, String revision, String sha256, long bytes) {
        String file = modelId(size) + ".gguf";
        return new Artifact(file, URI.create("https://huggingface.co/pfnet/plamo-3-translate-" + size
                + "-GGUF/resolve/" + revision + "/" + file), sha256, bytes);
    }
}
