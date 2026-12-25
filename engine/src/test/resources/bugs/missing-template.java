package demo;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.ModelAndView;

@Controller
public class Main {
    @GetMapping("/a")
    public String list() {
        return "notes/list";
    }

    @GetMapping("/b")
    public String part() {
        return "notes/list :: rows";
    }

    @GetMapping("/c")
    public String gone(@RequestParam boolean isNew) {
        if (isNew) {
            return "redirect:/a";
        }
        return "notes/edit"; // bad
    }

    @GetMapping("/d")
    public ModelAndView terms() {
        return new ModelAndView("terms"); // bad
    }

    @GetMapping("/e")
    @ResponseBody
    public String text() {
        return "ok";
    }

    @GetMapping("/f")
    public String error() {
        return "error";
    }

    @GetMapping("/g")
    public String app() {
        return "/index.html";
    }

    public String helper() {
        return "helper";
    }

    public static void main(String[] args) {
        System.out.println(new Main().helper());
    }
}
// file: templates/notes/list.html
<p></p>
