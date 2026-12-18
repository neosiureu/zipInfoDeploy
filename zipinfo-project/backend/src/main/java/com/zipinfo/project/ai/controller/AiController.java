package com.zipinfo.project.ai.controller;

import com.zipinfo.project.ai.model.service.AiReply;
import com.zipinfo.project.ai.model.service.AiService;
import com.zipinfo.project.member.model.dto.Member;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 비교의 두 길(7-1d 설계 b판 4·5절). 껍데기다: 로그인 회원 번호(없으면 null)와 몸 글을 {@link AiService}에 넘기고 받은 답을 돌려준다.
 * 회원 클래스는 member.model.dto.Member다(admin 쪽 같은 이름을 들이면 오류 없이 늘 401이 된다).
 * 몸은 글로 받는다. 스프링이 JSON을 먼저 읽으면 로그인 없는 요청의 틀린 몸이 401보다 먼저 400이 된다.
 */
@RestController
@RequestMapping("/api/ai")
public class AiController {
    private final AiService service;

    public AiController(AiService service) {
        this.service = service;
    }

    @PostMapping("/price-compare")
    public ResponseEntity<Map<String, Object>> submit(@AuthenticationPrincipal Member loginMember, @RequestBody(required = false) String body) {
        return answer(service.submit(loginMember == null ? null : loginMember.getMemberNo(), body));
    }

    @GetMapping("/price-compare/{job}")
    public ResponseEntity<Map<String, Object>> poll(@AuthenticationPrincipal Member loginMember, @PathVariable("job") String job) {
        return answer(service.poll(loginMember == null ? null : loginMember.getMemberNo(), job));
    }

    private static ResponseEntity<Map<String, Object>> answer(AiReply r) {
        return ResponseEntity.status(r.status()).contentType(MediaType.APPLICATION_JSON).body(r.body());
    }
}
