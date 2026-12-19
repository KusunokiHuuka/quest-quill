package dev.ftbqtranslate.core.runtime;

import java.net.URI;
import java.util.List;
import java.util.Optional;

/**
 * The llama.cpp builds the mod downloads. Pinned to one tested release; the hashes are GitHub's
 * published asset digests. Never "latest": a newer build could change the output or break.
 */
public final class RuntimeCatalog {
    public static final String BUILD = "b13513";
    private static final String BASE = "https://github.com/ggml-org/llama.cpp/releases/download/" + BUILD + "/";

    /**
     * @param id       install folder name, e.g. {@code b13513-vulkan}
     * @param archives downloaded and extracted into the same folder (CUDA needs its runtime too)
     * @param gpu      offload layers to the GPU ({@code -ngl}); false for CPU builds
     */
    public record RuntimeSpec(String id, List<Artifact> archives, boolean gpu) {
        public long size() {
            return archives.stream().mapToLong(Artifact::size).sum();
        }
    }

    private RuntimeCatalog() {
    }

    public static Optional<RuntimeSpec> find(Platform p, Accelerator acc) {
        return switch (p.os()) {
            case WINDOWS -> windows(p.arch(), acc);
            case LINUX -> linux(p.arch(), acc);
            case MACOS -> p.arch() == Platform.Arch.ARM64
                    ? Optional.of(spec("metal", acc != Accelerator.CPU,
                    a("llama-b13513-bin-macos-arm64.tar.gz", "292c67c02f76389fd2fcd241eff4548206acfb91c68d95cb097abe63807074c5", 17855469)))
                    : Optional.empty();
            case OTHER -> Optional.empty();
        };
    }

    private static Optional<RuntimeSpec> windows(Platform.Arch arch, Accelerator acc) {
        if (arch == Platform.Arch.X64) {
            return Optional.of(switch (acc) {
                case AUTO, VULKAN -> spec("vulkan", true,
                        a("llama-b13513-bin-win-vulkan-x64.zip", "d6582557543390154f70478e4bc72b663f20bed70dcc6df5a0d3b1925bbda962", 31041387));
                case CUDA -> spec("cuda12", true,
                        a("llama-b13513-bin-win-cuda-12.4-x64.zip", "2609a9d5af58bf0f8ed1cc9ae9b30f86be1b72ac6e55d214df64c1cd472faa99", 407798659),
                        a("cudart-llama-bin-win-cuda-12.4-x64.zip", "8c79a9b226de4b3cacfd1f83d24f962d0773be79f1e7b75c6af4ded7e32ae1d6", 391443627));
                case CPU -> spec("cpu", false,
                        a("llama-b13513-bin-win-cpu-x64.zip", "a831d156f8834afa32381dfbad2ff6c831e03a82bd73eff2ba64dd8acc269907", 27716534));
            });
        }
        if (arch == Platform.Arch.ARM64) {
            return switch (acc) {
                case AUTO, VULKAN -> Optional.of(spec("vulkan", true,
                        a("llama-b13513-bin-win-vulkan-arm64.zip", "5866db48a0ac8cacd3ef9dc6fc7a3f9cd3733146756132a15669a312e4664851", 19224237)));
                case CPU -> Optional.of(spec("cpu", false,
                        a("llama-b13513-bin-win-cpu-arm64.zip", "3e564cbdd34e9bf99be3124136edde8fb1543514c37cb77d967b5a60b42b1918", 15549308)));
                case CUDA -> Optional.empty();
            };
        }
        return Optional.empty();
    }

    private static Optional<RuntimeSpec> linux(Platform.Arch arch, Accelerator acc) {
        if (arch == Platform.Arch.X64) {
            return Optional.of(switch (acc) {
                case AUTO, VULKAN -> spec("vulkan", true,
                        a("llama-b13513-bin-ubuntu-vulkan-x64.tar.gz", "87913a51e7749b73bb23d9d46b034000a08d13480cdc67fddbe90f1d43985f42", 29358097));
                case CUDA -> spec("cuda12", true,
                        a("llama-b13513-bin-ubuntu-cuda-12.8-x64.tar.gz", "e0493bd25711431451b1ab058ee552ffe5e634dfe72751ebc5c2fad251eb4cba", 254063636),
                        a("cudart-llama-b13513-bin-ubuntu-cuda-12.8-x64.tar.gz", "c73d80be0362919ec91e2f039e6445d4ffe09dff367357b65fa3a54df98d3838", 594379615));
                case CPU -> spec("cpu", false,
                        a("llama-b13513-bin-ubuntu-x64.tar.gz", "05d58c20438dad03cc909f2b1513aa226e52df47f28cf12bf23cad220525c210", 24787476));
            });
        }
        if (arch == Platform.Arch.ARM64) {
            return switch (acc) {
                case AUTO, VULKAN -> Optional.of(spec("vulkan", true,
                        a("llama-b13513-bin-ubuntu-vulkan-arm64.tar.gz", "6aa15978ee6abb3d2b91fe3c5ef66f2ff3e15e9a8ac7612d918c433cbcdb1985", 24742541)));
                case CPU -> Optional.of(spec("cpu", false,
                        a("llama-b13513-bin-ubuntu-arm64.tar.gz", "015abfe26ba1b4cd78e6e069da474d581a02f48cdd1b6385f4708ce16b1cc377", 20189743)));
                case CUDA -> Optional.empty();
            };
        }
        return Optional.empty();
    }

    private static RuntimeSpec spec(String variant, boolean gpu, Artifact... archives) {
        return new RuntimeSpec(BUILD + "-" + variant, List.of(archives), gpu);
    }

    private static Artifact a(String file, String sha256, long size) {
        return new Artifact(file, URI.create(BASE + file), sha256, size);
    }
}
