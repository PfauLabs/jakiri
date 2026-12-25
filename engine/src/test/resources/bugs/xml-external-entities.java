package demo;

import java.io.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.InputSource;

@RestController
public final class Main {
    @PostMapping("/text")
    public String text(@RequestBody String xml) throws Exception {
        var builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        return builder.parse(new InputSource(new StringReader(xml))).toString(); // bad
    }

    @PostMapping("/file")
    public String file(@RequestParam MultipartFile file) throws Exception {
        return read(file.getInputStream());
    }

    private static String read(InputStream in) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in).toString(); // bad
    }

    @PostMapping("/safe")
    public String safe(@RequestBody String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).toString();
    }

    @GetMapping("/own")
    public String own() throws Exception {
        try (var in = Main.class.getResourceAsStream("/own.xml")) {
            return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in).toString();
        }
    }
}
