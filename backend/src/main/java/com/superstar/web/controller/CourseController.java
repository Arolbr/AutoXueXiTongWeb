package com.superstar.web.controller;

import com.superstar.web.entity.AppUser;
import com.superstar.web.service.CourseService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/courses")
public class CourseController {

    private final CourseService service;

    public CourseController(CourseService service) {
        this.service = service;
    }

    @GetMapping("/debug")
    public List<String> debug(HttpServletRequest req) throws Exception {
        AppUser u = (AppUser) req.getAttribute("appUser");
        return service.debug(u);
    }

    @GetMapping
    public List<Map<String, String>> list(HttpServletRequest req) throws Exception {
        AppUser u = (AppUser) req.getAttribute("appUser");
        return service.list(u);
    }
}
