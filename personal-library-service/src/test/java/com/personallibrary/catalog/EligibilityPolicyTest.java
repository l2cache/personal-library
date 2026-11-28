package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.personallibrary.TestPdfFactory;
import com.personallibrary.catalog.UploadRejectedException.Reason;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EligibilityPolicyTest {

    static final long LIMIT_BYTES = 209_715_200L;

    final EligibilityPolicy policy = new EligibilityPolicy(new UploadProperties(LIMIT_BYTES, 2000));

    @TempDir
    Path dir;

    @Test
    void sizeLimitIsInclusive() {
        assertThatCode(() -> policy.checkSize(LIMIT_BYTES)).doesNotThrowAnyException();
        assertRejected(() -> policy.checkSize(LIMIT_BYTES + 1), Reason.TOO_LARGE);
    }

    @Test
    void pageLimitIsInclusive() throws IOException {
        assertThat(policy.inspect(file(TestPdfFactory.pdf(2000, "a")))).isEqualTo(2000);
        assertRejected(() -> policy.inspect(file(TestPdfFactory.pdf(2001, "b"))), Reason.TOO_MANY_PAGES);
        assertThatCode(() -> policy.checkPageCount(2000)).doesNotThrowAnyException();
        assertRejected(() -> policy.checkPageCount(2001), Reason.TOO_MANY_PAGES);
    }

    @Test
    void limitsAreConfigurable() throws IOException {
        EligibilityPolicy small = new EligibilityPolicy(new UploadProperties(100, 3));
        assertThatCode(() -> small.checkSize(100)).doesNotThrowAnyException();
        assertRejected(() -> small.checkSize(101), Reason.TOO_LARGE);
        assertThat(small.inspect(file(TestPdfFactory.pdf(3, "c")))).isEqualTo(3);
        assertRejected(() -> small.inspect(file(TestPdfFactory.pdf(4, "d"))), Reason.TOO_MANY_PAGES);
    }

    @Test
    void magicMustBePdfHeader() {
        byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        assertThatCode(() -> policy.checkMagic(pdf, 5)).doesNotThrowAnyException();
        assertRejected(() -> policy.checkMagic("PK\u0003\u0004zip".getBytes(StandardCharsets.ISO_8859_1), 5),
                Reason.NOT_PDF);
        assertRejected(() -> policy.checkMagic(pdf, 4), Reason.NOT_PDF);
        assertRejected(() -> policy.checkMagic(new byte[5], 0), Reason.NOT_PDF);
    }

    @Test
    void contentTypeMustBePdfOrGenericBinary() {
        assertThatCode(() -> policy.checkContentType("application/pdf")).doesNotThrowAnyException();
        assertThatCode(() -> policy.checkContentType("application/PDF; charset=binary")).doesNotThrowAnyException();
        assertThatCode(() -> policy.checkContentType("application/octet-stream")).doesNotThrowAnyException();
        assertThatCode(() -> policy.checkContentType(null)).doesNotThrowAnyException();
        assertRejected(() -> policy.checkContentType("application/epub+zip"), Reason.NOT_PDF);
        assertRejected(() -> policy.checkContentType("text/plain"), Reason.NOT_PDF);
    }

    @Test
    void fileWithPdfHeaderButBrokenStructureIsRejected() throws IOException {
        Path broken = dir.resolve("broken.pdf");
        Files.writeString(broken, "%PDF-1.4\nthis is not a pdf at all", StandardCharsets.US_ASCII);
        assertRejected(() -> policy.inspect(broken), Reason.NOT_PDF);
    }

    @Test
    void pdfWithoutPagesGetsASpecificMessage() throws IOException {
        Path empty = file(TestPdfFactory.pdf(0, "no-pages"));
        assertThatThrownBy(() -> policy.inspect(empty)).isInstanceOfSatisfying(UploadRejectedException.class,
                e -> assertThat(e.getMessage()).isEqualTo("The PDF has no pages"));
    }

    @Test
    void unreadableLocalFileIsAnIoFailureNotARejection() {
        Path missing = dir.resolve("missing.pdf");
        assertThatThrownBy(() -> policy.inspect(missing)).isInstanceOf(IOException.class)
                .isNotInstanceOf(UploadRejectedException.class);
    }

    @Test
    void userPasswordIsRejected() throws IOException {
        Path encrypted = file(TestPdfFactory.encrypted("secret", "owner", "e"));
        assertRejected(() -> policy.inspect(encrypted), Reason.ENCRYPTED);
    }

    @Test
    void ownerPasswordOnlyIsAccepted() throws IOException {
        Path restricted = file(TestPdfFactory.encrypted("", "owner", "o"));
        assertThat(policy.inspect(restricted)).isEqualTo(1);
    }

    private Path file(byte[] content) throws IOException {
        return Files.write(Files.createTempFile(dir, "t", ".pdf"), content);
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(UploadRejectedException.class,
                e -> assertThat(e.reason()).isEqualTo(reason));
    }
}
