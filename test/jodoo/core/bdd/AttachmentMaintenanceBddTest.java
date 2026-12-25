package jodoo.core.bdd;

import jodoo.core.ir.AttachmentFilestore;
import jodoo.core.ir.AttachmentImageProcessor;
import jodoo.core.ir.AttachmentMaintenance;
import jodoo.core.ir.AttachmentService;
import jodoo.core.ir.IrDefs;
import jodoo.core.orm.Env;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/attachment_maintenance.feature. */
public class AttachmentMaintenanceBddTest {

    private static Fixtures.Runtime irWithFilestore(AttachmentFilestore fs) throws Exception {
        Fixtures.Runtime r = ir();
        app(r.mgr(), r.store(), fs);
        return r;
    }

    private static void app(jodoo.core.meta.RegistryManager mgr, jodoo.core.store.Store store,
                            AttachmentFilestore fs) {
        jodoo.core.module.ModuleManager modules = new jodoo.core.module.ModuleManager(mgr, store);
        new jodoo.core.module.ModuleMetaAdmin(mgr, store, modules);
        modules.register(jodoo.core.web.WebBackend.manifest());
        modules.install(jodoo.core.web.WebBackend.NAME);
        new jodoo.core.web.WebApp(mgr, store, modules, new jodoo.core.ir.AclService(), fs);
    }

    @Test("Given an IR runtime with a filestore and a linked attachment; when the linked record disappears without cascading; then the cleanup checklist lists only the orphaned attachment and unreferenced checksums; when I run a dry-run cleanup; then no rows or files are removed; when I apply the delayed checklist; then the orphan and its filestore file are removed while healthy attachments remain")
    public void delayedOrphanChecklistCleanup() throws Exception {
        Path root = Files.createTempDirectory("jodoo-attachment-maintenance-");
        AttachmentFilestore fs = new AttachmentFilestore(root);
        Fixtures.Runtime r = irWithFilestore(fs);
        Env env = r.env();
        int target = AttachmentService.validateAndCreate(env, Map.of(
                "name", "target.txt", "datas", Base64.getEncoder().encodeToString("target".getBytes(StandardCharsets.UTF_8))), fs);
        byte[] orphanBytes = "orphan-content".getBytes(StandardCharsets.UTF_8);
        byte[] healthyBytes = "healthy-content".getBytes(StandardCharsets.UTF_8);
        int orphan = AttachmentService.validateAndCreate(env, Map.of(
                "name", "orphan.txt", "res_model", AttachmentService.MODEL, "res_id", target,
                "datas", Base64.getEncoder().encodeToString(orphanBytes)), fs);
        int healthy = AttachmentService.validateAndCreate(env, Map.of(
                "name", "healthy.txt", "datas", Base64.getEncoder().encodeToString(healthyBytes)), fs);
        String orphanChecksum = AttachmentService.checksum(orphanBytes);
        String healthyChecksum = AttachmentService.checksum(healthyBytes);
        String targetChecksum = AttachmentService.checksum("target".getBytes(StandardCharsets.UTF_8));

        // Simulate a record deleted outside Env (without attachment cascade).
        r.store().delete(AttachmentService.MODEL, target);
        AttachmentMaintenance.Checklist plan = AttachmentMaintenance.checklist(env, fs);
        eq(plan.attachments().size(), 1);
        eq(plan.attachments().get(0).id(), orphan);
        eq(plan.attachments().get(0).reason(), "missing linked record");
        eq(plan.unreferencedChecksums(), List.of(targetChecksum));
        isTrue(plan.createdAtMillis() > 0);

        AttachmentMaintenance.CleanupResult dry = AttachmentMaintenance.cleanup(env, fs, plan, true);
        eq(dry.deletedAttachments(), 0);
        eq(dry.removedFiles(), 0);
        isTrue(dry.dryRun());
        isTrue(env.read(AttachmentService.MODEL, orphan, "name") != null);

        AttachmentMaintenance.CleanupResult done = AttachmentMaintenance.cleanup(env, fs, plan, false);
        eq(done.deletedAttachments(), 1);
        eq(done.removedFiles(), 2);
        isFalse(done.dryRun());
        isTrue(env.search(AttachmentService.MODEL, List.of(List.of("id", "=", orphan))).isEmpty());
        eq(env.read(AttachmentService.MODEL, healthy, "checksum"), healthyChecksum);
        isTrue(fs.get(healthyChecksum) != null);
        isTrue(fs.get(orphanChecksum) == null);
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
        byte[] pixels = ((java.awt.image.DataBufferByte) image.getRaster().getDataBuffer()).getData();
        new java.util.Random(7).nextBytes(pixels);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        isTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }

    @Test("Given a PNG image larger than the maximum attachment dimension; when I create an ir.attachment with the image bytes and a filestore; then the stored image dimensions are clamped to the maximum with aspect ratio preserved; and the checksum, file size and store_fname match the resized bytes; when I upload a small image or a non-image document; then its bytes remain unchanged")
    public void oversizedImagesAreAutoResized() throws Exception {
        Path root = Files.createTempDirectory("jodoo-attachment-image-");
        AttachmentFilestore fs = new AttachmentFilestore(root);
        Env env = irWithFilestore(fs).env();
        byte[] large = png(2400, 1200);
        isTrue(large.length > 0);
        int id = AttachmentService.validateAndCreate(env, Map.of(
                "name", "wide.png", "mimetype", "image/png",
                "datas", Base64.getEncoder().encodeToString(large)), fs);
        eq(env.read(AttachmentService.MODEL, id, "image_width"),
                AttachmentImageProcessor.MAX_DIMENSION);
        eq(env.read(AttachmentService.MODEL, id, "image_height"),
                AttachmentImageProcessor.MAX_DIMENSION / 2);
        int size = ((Number) env.read(AttachmentService.MODEL, id, "file_size")).intValue();
        isTrue(size < large.length, "resized PNG must be smaller than original");
        String checksum = String.valueOf(env.read(AttachmentService.MODEL, id, "checksum"));
        eq(env.read(AttachmentService.MODEL, id, "store_fname"), checksum);
        byte[] stored = Base64.getDecoder().decode(
                String.valueOf(env.read(AttachmentService.MODEL, id, "datas")));
        eq(stored.length, size);
        eq(AttachmentService.checksum(stored), checksum);
        isTrue(java.util.Arrays.equals(fs.get(checksum), stored));

        byte[] small = png(100, 50);
        int smallId = AttachmentService.validateAndCreate(env, Map.of(
                "name", "small.png", "mimetype", "image/png",
                "datas", Base64.getEncoder().encodeToString(small)), fs);
        eq(env.read(AttachmentService.MODEL, smallId, "image_width"), 100);
        eq(env.read(AttachmentService.MODEL, smallId, "image_height"), 50);
        eq(env.read(AttachmentService.MODEL, smallId, "checksum"), AttachmentService.checksum(small));

        byte[] text = "plain text".getBytes(StandardCharsets.UTF_8);
        int textId = AttachmentService.validateAndCreate(env, Map.of(
                "name", "note.txt", "datas", Base64.getEncoder().encodeToString(text)), fs);
        eq(env.read(AttachmentService.MODEL, textId, "checksum"), AttachmentService.checksum(text));
        isTrue(env.read(AttachmentService.MODEL, textId, "image_width") == null);
    }
}
