package com.example.mandujoa.api;

import com.example.mandujoa.api.ui.ScreenSwitches;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** The Mandujoa home page: links to the screens this environment serves. */
@Controller
public class HomeController {

    private final ScreenSwitches switches;

    public HomeController(ScreenSwitches switches) {
        this.switches = switches;
    }

    @GetMapping("/")
    public String home(Model model) {
        model.addAttribute("screens", switches.getAvailable());
        return "index";
    }
}
