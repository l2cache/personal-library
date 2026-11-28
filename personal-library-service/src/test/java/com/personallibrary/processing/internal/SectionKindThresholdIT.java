package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.KindBasis;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** When no answer reaches the threshold of the decision file, the keyword and level rule decides every kind. */
class SectionKindThresholdIT extends AbstractSectionIT {

    private static final Path PROMPTS = unreachableThreshold();

    private static Path unreachableThreshold() {
        try (InputStream in = SectionKindThresholdIT.class.getResourceAsStream("/prompts/processing/section-kind.md")) {
            String file = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("accept-at: 0.6", "accept-at: 0.99").replace("openai: 0.6", "openai: 0.99");
            Path root = Files.createTempDirectory("pl-prompts-kind");
            Files.createDirectories(root.resolve("processing"));
            Files.writeString(root.resolve("processing/section-kind.md"), file, StandardCharsets.UTF_8);
            return root;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void promptsDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", PROMPTS::toString);
    }

    @Test
    void belowTheThresholdTheHeuristicDecidesAndSaysSo() throws Exception {
        UUID id = upload(TocBooks.contentsAtBack("kinds-threshold-" + System.nanoTime(), true));
        engine.runUntilIdle();

        SectionTree tree = tree(id);
        assertThat(calls(id, "SECTION_KIND")).isEqualTo(1);
        assertThat(tree.sections()).filteredOn(s -> s.pageBasis() != SectionTree.PageBasis.IMPLIED)
                .allSatisfy(s -> assertThat(s.kindBasis()).isEqualTo(KindBasis.HEURISTIC));
        assertThat(section(tree, "Bibliography").kind()).isEqualTo(Kind.BIBLIOGRAPHY);
        assertThat(section(tree, "Index").kind()).isEqualTo(Kind.INDEX);
        assertThat(section(tree, "Chapter 2 Attention").kind()).isEqualTo(Kind.CHAPTER);
        assertThat(section(tree, "2.1 Selective attention").kind()).isEqualTo(Kind.SECTION);
    }
}
