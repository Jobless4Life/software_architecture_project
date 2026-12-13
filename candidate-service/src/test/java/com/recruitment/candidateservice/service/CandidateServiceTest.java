package com.recruitment.candidateservice.service;

import com.recruitment.candidateservice.client.ApplicationAssignmentClient;
import com.recruitment.candidateservice.domain.Candidate;
import com.recruitment.candidateservice.domain.CandidateDocument;
import com.recruitment.candidateservice.domain.CandidateSource;
import com.recruitment.candidateservice.domain.TalentStatus;
import com.recruitment.candidateservice.dto.BulkCvUploadResponse;
import com.recruitment.candidateservice.dto.CandidateResponse;
import com.recruitment.candidateservice.dto.CreateCandidateRequest;
import com.recruitment.candidateservice.dto.CvUploadResponse;
import com.recruitment.candidateservice.dto.ParsedCvData;
import com.recruitment.candidateservice.exception.DuplicateCandidateEmailException;
import com.recruitment.candidateservice.exception.BadRequestException;
import com.recruitment.candidateservice.repository.CandidateDocumentRepository;
import com.recruitment.candidateservice.repository.CandidateRepository;
import com.recruitment.candidateservice.repository.TagRepository;
import com.recruitment.candidateservice.security.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import com.recruitment.candidateservice.domain.ParseStatus;
import com.recruitment.candidateservice.domain.Tag;
import com.recruitment.candidateservice.exception.InvalidFileException;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CandidateServiceTest {

    @Mock
    private CandidateRepository candidateRepository;
    @Mock
    private TagRepository tagRepository;
    @Mock
    private CandidateDocumentRepository documentRepository;
    @Mock
    private FileStorageService fileStorageService;
    @Mock
    private CvParseService cvParseService;
    @Mock
    private ApplicationAssignmentClient assignmentClient;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private ApplicationEventPublisher events;

    private CandidateService candidateService;

    private final UserPrincipal hr = new UserPrincipal(
            UUID.fromString("11111111-1111-1111-1111-111111111111"),
            "hr@company.com",
            "HR"
    );

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        candidateService = new CandidateService(
                candidateRepository,
                tagRepository,
                documentRepository,
                fileStorageService,
                cvParseService,
                assignmentClient,
                transactionManager,
                events
        );
    }

    @Test
    void createSavesCandidateInPool() {
        CreateCandidateRequest request = new CreateCandidateRequest(
                "Alice", "Smith", "alice@example.com", "+123", List.of("Java")
        );
        when(candidateRepository.existsByEmailIgnoreCaseAndDeletedAtIsNull("alice@example.com")).thenReturn(false);
        when(tagRepository.findByNameIgnoreCase("java")).thenReturn(Optional.empty(), Optional.of(tag("java")));
        when(candidateRepository.save(any(Candidate.class))).thenAnswer(invocation -> {
            Candidate candidate = invocation.getArgument(0);
            setId(candidate, UUID.fromString("22222222-2222-2222-2222-222222222222"));
            return candidate;
        });

        CandidateResponse response = candidateService.create(request, hr, CandidateSource.MANUAL);

        assertThat(response.email()).isEqualTo("alice@example.com");
        assertThat(response.talentStatus()).isEqualTo(TalentStatus.IN_POOL);
        assertThat(response.source()).isEqualTo(CandidateSource.MANUAL);
        assertThat(response.createdByUserId()).isEqualTo(hr.getId());
        assertThat(response.tags()).contains("java");
    }

    @Test
    void createRejectsDuplicateEmail() {
        when(candidateRepository.existsByEmailIgnoreCaseAndDeletedAtIsNull("alice@example.com")).thenReturn(true);

        assertThatThrownBy(() -> candidateService.create(
                new CreateCandidateRequest("Alice", "Smith", "alice@example.com", null, List.of()),
                hr,
                CandidateSource.MANUAL
        )).isInstanceOf(DuplicateCandidateEmailException.class);
    }

    @Test
    void createRejectsInvalidTag() {
        when(candidateRepository.existsByEmailIgnoreCaseAndDeletedAtIsNull("alice@example.com")).thenReturn(false);

        assertThatThrownBy(() -> candidateService.create(
                new CreateCandidateRequest("Alice", "Smith", "alice@example.com", null, List.of("Bad Tag!")),
                hr,
                CandidateSource.MANUAL
        )).isInstanceOf(BadRequestException.class);
    }

    @Test
    void uploadCvStoresFileAndQueuesParsingWithoutWaitingForIt() {
        UUID candidateId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        Candidate candidate = candidate(candidateId);
        MockMultipartFile file = new MockMultipartFile(
                "file", "alice.pdf", "application/pdf", "%PDF-1.4 cv".getBytes(StandardCharsets.UTF_8)
        );

        when(candidateRepository.findByIdAndDeletedAtIsNull(candidateId)).thenReturn(Optional.of(candidate));
        when(fileStorageService.storeCv(candidateId, file)).thenReturn(
                new FileStorageService.StoredFile("alice.pdf", "uploads/alice.pdf", "application/pdf", 11)
        );
        when(documentRepository.save(any(CandidateDocument.class))).thenAnswer(invocation -> {
            CandidateDocument document = invocation.getArgument(0);
            setDocumentId(document, UUID.fromString("33333333-3333-3333-3333-333333333333"));
            return document;
        });

        CvUploadResponse response = candidateService.uploadCv(candidateId, file, hr);

        assertThat(response.document().originalFilename()).isEqualTo("alice.pdf");
        assertThat(response.document().parseStatus()).isEqualTo(ParseStatus.PENDING);
        assertThat(response.parsed()).isNull();
        verify(cvParseService, never()).parse(any());
        verify(cvParseService, never()).parseBytes(any(), any());
        verify(events).publishEvent(new CvStoredEvent(
                UUID.fromString("33333333-3333-3333-3333-333333333333"), "uploads/alice.pdf", "pdf"));
    }

    @Test
    void uploadCvRejectsScriptBeforeStoringIt() {
        UUID candidateId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        when(candidateRepository.findByIdAndDeletedAtIsNull(candidateId)).thenReturn(Optional.of(candidate(candidateId)));
        MockMultipartFile script = new MockMultipartFile(
                "file", "cv.pdf", "application/pdf", "#!/bin/sh".getBytes(StandardCharsets.UTF_8)
        );

        assertThatThrownBy(() -> candidateService.uploadCv(candidateId, script, hr))
                .isInstanceOf(InvalidFileException.class);
        verify(fileStorageService, never()).storeCv(any(), any(org.springframework.web.multipart.MultipartFile.class));
        verify(events, never()).publishEvent(any());
    }

    @Test
    void applyParsedCvFillsEmptyPhoneAndTagsAndMarksDocumentParsed() {
        UUID candidateId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID documentId = UUID.fromString("33333333-3333-3333-3333-333333333333");
        Candidate candidate = candidate(candidateId);
        CandidateDocument document = new CandidateDocument();
        setDocumentId(document, documentId);
        document.setCandidate(candidate);
        document.setParseStatus(ParseStatus.PENDING);
        ParsedCvData parsed = new ParsedCvData(
                "Alice", "Smith", "alice@example.com", "+15551234567", List.of("java"), "preview"
        );
        Tag java = new Tag();
        java.setName("java");

        when(documentRepository.findById(documentId)).thenReturn(Optional.of(document));
        when(tagRepository.findByNameIgnoreCase("java")).thenReturn(Optional.empty(), Optional.of(java));
        when(candidateRepository.save(any(Candidate.class))).thenAnswer(invocation -> invocation.getArgument(0));

        candidateService.applyParsedCv(documentId, parsed);

        assertThat(candidate.getPhone()).isEqualTo("+15551234567");
        assertThat(candidate.getTags()).extracting(Tag::getName).contains("java");
        assertThat(document.getParseStatus()).isEqualTo(ParseStatus.PARSED);
        assertThat(document.getParsedAt()).isNotNull();
        verify(tagRepository).insertIfAbsent(any(), org.mockito.ArgumentMatchers.eq("java"));
    }

    private static Tag tag(String name) {
        Tag tag = new Tag();
        tag.setName(name);
        return tag;
    }

    private Candidate candidate(UUID id) {
        Candidate candidate = new Candidate();
        setId(candidate, id);
        candidate.setFirstName("Alice");
        candidate.setLastName("Smith");
        candidate.setEmail("alice@example.com");
        candidate.setPhone(null);
        candidate.setSource(CandidateSource.MANUAL);
        candidate.setTalentStatus(TalentStatus.IN_POOL);
        candidate.setCreatedByUserId(hr.getId());
        return candidate;
    }

    @Test
    void uploadCvBulkSucceedsForValidTxtAndFailsInvalidType() {
        MockMultipartFile good = new MockMultipartFile(
                "files",
                "bob.pdf",
                "application/pdf",
                "%PDF-1.4\nBob Jones\nbob@example.com\nSkills: Python\n".getBytes(StandardCharsets.UTF_8)
        );
        MockMultipartFile bad = new MockMultipartFile(
                "files",
                "notes.exe",
                "application/octet-stream",
                "x".getBytes(StandardCharsets.UTF_8)
        );

        when(cvParseService.parseBytes(any(byte[].class), org.mockito.ArgumentMatchers.eq("pdf"))).thenReturn(new ParsedCvData(
                "Bob", "Jones", "bob@example.com", null, List.of("python"), "preview"
        ));
        when(cvParseService.parseBytes(any(byte[].class), org.mockito.ArgumentMatchers.eq("exe")))
                .thenThrow(new com.recruitment.candidateservice.exception.InvalidFileException(
                        "CV must be a PDF or DOCX of at most 5 MB"
                ));
        when(candidateRepository.existsByEmailIgnoreCaseAndDeletedAtIsNull("bob@example.com")).thenReturn(false);
        when(tagRepository.findByNameIgnoreCase("python")).thenReturn(Optional.empty(), Optional.of(tag("python")));
        when(candidateRepository.save(any(Candidate.class))).thenAnswer(invocation -> {
            Candidate candidate = invocation.getArgument(0);
            setId(candidate, UUID.fromString("44444444-4444-4444-4444-444444444444"));
            return candidate;
        });
        when(fileStorageService.storeCv(any(), any(), any(byte[].class), any())).thenReturn(
                new FileStorageService.StoredFile("bob.pdf", "uploads/bob.pdf", "application/pdf", 10)
        );
        when(documentRepository.save(any(CandidateDocument.class))).thenAnswer(invocation -> {
            CandidateDocument document = invocation.getArgument(0);
            setDocumentId(document, UUID.fromString("55555555-5555-5555-5555-555555555555"));
            return document;
        });

        BulkCvUploadResponse response = candidateService.uploadCvBulk(new MockMultipartFile[]{good, bad}, hr);

        assertThat(response.items()).hasSize(2);
        assertThat(response.items().get(0).success()).isTrue();
        assertThat(response.items().get(0).candidate().email()).isEqualTo("bob@example.com");
        assertThat(response.items().get(1).success()).isFalse();
        assertThat(response.items().get(1).error()).contains("PDF");
    }

    private static void setId(Candidate candidate, UUID id) {
        try {
            var field = Candidate.class.getDeclaredField("id");
            field.setAccessible(true);
            field.set(candidate, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setDocumentId(CandidateDocument document, UUID id) {
        try {
            var field = CandidateDocument.class.getDeclaredField("id");
            field.setAccessible(true);
            field.set(document, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
