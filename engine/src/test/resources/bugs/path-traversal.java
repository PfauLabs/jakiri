package demo;

import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public final class Main {
    private static final Path ROOT = Path.of("data");

    @GetMapping("/read")
    public String read(@RequestParam String name) throws IOException {
        return Files.readString(ROOT.resolve(name)); // bad
    }

    @PostMapping("/upload")
    public void upload(MultipartFile file) throws IOException {
        file.transferTo(ROOT.resolve(file.getOriginalFilename())); // bad
    }

    @PostMapping("/upload-checked")
    public void uploadChecked(MultipartFile file) throws IOException {
        var target = ROOT.resolve(file.getOriginalFilename()).normalize();
        if (!target.startsWith(ROOT)) {
            throw new IOException("outside of the folder");
        }
        file.transferTo(target);
    }

    @PostMapping("/upload-name-only")
    public void uploadNameOnly(MultipartFile file) throws IOException {
        file.transferTo(ROOT.resolve(Path.of(file.getOriginalFilename()).getFileName()));
    }

    /** A segment of the URL has no slash. */
    @GetMapping("/{id}")
    public String segment(@PathVariable String id) throws IOException {
        return Files.readString(ROOT.resolve(id));
    }

    /** There is no folder with the name `user-..`. */
    @GetMapping("/prefix")
    public String prefix(@RequestParam String name) throws IOException {
        return Files.readString(ROOT.resolve("user-" + name));
    }

    static void unpack(ZipInputStream in) throws IOException {
        for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
            Files.copy(in, ROOT.resolve(entry.getName())); // bad
        }
    }

    static void unpackChecked(ZipInputStream in) throws IOException {
        for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
            var target = ROOT.resolve(entry.getName());
            requireInside(ROOT, target);
            Files.copy(in, target);
        }
    }

    private static void requireInside(Path folder, Path target) throws IOException {
        if (target.normalize().startsWith(folder)) {
            return;
        }
        throw new IOException("outside of the folder");
    }

    public static void main(String[] args) throws IOException {
        unpack(new ZipInputStream(InputStream.nullInputStream()));
        unpackChecked(new ZipInputStream(InputStream.nullInputStream()));
        System.out.println(new Main());
    }
}
