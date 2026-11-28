package com.personallibrary.system.web;

import com.personallibrary.system.SystemInfo;
import com.personallibrary.system.SystemInfoService;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system")
class SystemInfoController {

    private final SystemInfoService service;

    SystemInfoController(SystemInfoService service) {
        this.service = service;
    }

    @GetMapping(path = "/info", produces = MediaType.APPLICATION_JSON_VALUE)
    SystemInfo info() {
        return service.info();
    }
}