package com.spire.agent.controller;

import com.spire.agent.model.CardInfo;
import com.spire.agent.service.CardService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/cards")
public class CardController {
    private final CardService service;

    public CardController(CardService service) {
        this.service = service;
    }

    @GetMapping("/search")
    public List<CardInfo> search(@RequestParam String gameCode, @RequestParam String locale,
                                 @RequestParam String keyword) {
        return service.searchByName(gameCode, locale, keyword);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalidParameter(IllegalArgumentException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
    }
}
