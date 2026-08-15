package com.example.ss2;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.regex.Pattern;

@Service
public class CandidateETLService {

    private final ChatModel chatModel;
    private final CandidateRepository candidateRepository;

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile(
                    "^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+$"
            );

    public CandidateETLService(
            ChatModel chatModel,
            CandidateRepository candidateRepository
    ) {
        this.chatModel = chatModel;
        this.candidateRepository = candidateRepository;
    }

    /**
     * ETL pipeline:
     *
     * Extract  -> nhận CV text
     * Transform -> LLM + BeanOutputConverter
     * Validate -> kiểm tra business rules
     * Load     -> lưu database
     */
    public Candidate processResume(String resumeText) {

        // =====================================================
        // 1. EXTRACT
        // =====================================================

        if (resumeText == null || resumeText.isBlank()) {
            throw new IllegalArgumentException(
                    "Resume text must not be empty"
            );
        }

        // =====================================================
        // 2. TRANSFORM
        // =====================================================

        BeanOutputConverter<CandidateExtraction> converter =
                new BeanOutputConverter<>(CandidateExtraction.class);

        String promptText = """
                You are an HR resume parser.

                Extract candidate information from the resume below.

                Return ONLY valid JSON matching this structure:

                %s

                Resume:
                %s
                """.formatted(
                converter.getFormat(),
                resumeText
        );

        Prompt prompt = new Prompt(promptText);

        String response = chatModel
                .call(prompt)
                .getResult()
                .getOutput()
                .getText();

        CandidateExtraction extraction =
                converter.convert(response);

        // =====================================================
        // 3. BUSINESS VALIDATION
        // =====================================================

        validateCandidate(extraction);

        // =====================================================
        // 4. LOAD
        // =====================================================

        Candidate candidate = new Candidate(
                extraction.fullName().trim(),
                extraction.phone(),
                extraction.email().trim().toLowerCase(),
                extraction.skills() == null
                        ? List.of()
                        : extraction.skills(),
                extraction.yearsExperience()
        );

        return saveCandidate(candidate);
    }

    /**
     * Validation nghiệp vụ.
     */
    private void validateCandidate(
            CandidateExtraction candidate
    ) {

        // Validation 1:
        // Họ tên không được null hoặc blank
        if (candidate == null) {
            throw new IllegalArgumentException(
                    "LLM extraction result must not be null"
            );
        }

        if (candidate.fullName() == null
                || candidate.fullName().isBlank()) {

            throw new IllegalArgumentException(
                    "Candidate full name must not be empty"
            );
        }

        // Validation 2:
        // Email phải đúng format
        if (candidate.email() == null
                || !EMAIL_PATTERN.matcher(
                candidate.email().trim()
        ).matches()) {

            throw new IllegalArgumentException(
                    "Candidate email is invalid"
            );
        }

        // Validation 3:
        // Số năm kinh nghiệm không được âm
        if (candidate.yearsExperience() == null
                || candidate.yearsExperience() < 0) {

            throw new IllegalArgumentException(
                    "Years of experience must be >= 0"
            );
        }
    }

    /**
     * Chỉ transaction phần thao tác Database.
     *
     * LLM call KHÔNG nằm trong transaction này.
     */
    @Transactional
    protected Candidate saveCandidate(Candidate candidate) {

        // Optional business rule:
        // Không cho phép duplicate email.
        if (candidateRepository.existsByEmail(
                candidate.getEmail()
        )) {
            throw new IllegalArgumentException(
                    "Candidate with this email already exists"
            );
        }

        return candidateRepository.save(candidate);
    }
}
