package demo;

import java.io.*;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.XMLInputFactory;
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

    record UserEntity(String name) {}

    /// The name of the class has nothing to do with the entities of XML.
    @PostMapping("/files")
    public String files(@RequestParam MultipartFile[] files) throws Exception {
        var result = "";
        for (var file : files) {
            result += importUser(file.getInputStream()).name();
        }
        return result;
    }

    private static UserEntity importUser(InputStream in) throws Exception {
        return new UserEntity(XMLInputFactory.newInstance().createXMLStreamReader(in).getText()); // bad
    }

    @PostMapping("/stream")
    public String stream(@RequestParam MultipartFile file) throws Exception {
        var factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        return factory.createXMLStreamReader(file.getInputStream()).getText();
    }

    private static final String NO_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";
    private static final String FEATURES = "http://xml.org/sax/features/";

    @PostMapping("/constant")
    public String constant(@RequestBody String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(NO_DOCTYPE, true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).toString();
    }

    @PostMapping("/parts")
    public String parts(@RequestBody String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(FEATURES + "external-general-entities", false);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).toString();
    }

    @PostMapping("/identity")
    public String identity(@RequestBody String xml) throws Exception {
        var server = "https://login.example.com/identity/";
        var builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        return server + builder.parse(new InputSource(new StringReader(xml))); // bad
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
