package com.example.veylora.Service;

import com.example.veylora.Model.Contact;
import com.example.veylora.Model.User;
import com.example.veylora.Repository.ContactRepository;
import com.example.veylora.Repository.UserRepository;
import com.example.veylora.dto.ContactImportResult;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ContactServiceTests {

    @Test
    void importCsvHandlesQuotedCommasEscapedQuotesNewlinesBomAndDuplicates() {
        ContactRepository contactRepo = mock(ContactRepository.class);
        UserRepository userRepo = mock(UserRepository.class);

        User user = new User();
        user.setId(1L);
        when(userRepo.findById(1L)).thenReturn(Optional.of(user));

        Contact existing = new Contact();
        existing.setPhone("+919999999999");
        existing.setEmail("dup@example.com");
        when(contactRepo.findByUser_Id(1L)).thenReturn(List.of(existing));

        List<Contact> saved = new ArrayList<>();
        when(contactRepo.save(any(Contact.class))).thenAnswer(inv -> {
            Contact c = inv.getArgument(0);
            saved.add(c);
            return c;
        });

        String csv = "\uFEFFname,phone,email,company,notes\n"
                + "\"Sharma, Rahul\",+91 98765-43210,RAHUL@Example.com,\"Acme \"\"Pro\"\", Inc.\",\"Line 1\nLine 2\"\n"
                + "Duplicate Phone,+919999999999,other@example.com,Co,\n"
                + "Bad Phone,,bad@example.com,Co,\n"
                + ",+919111111111,,Solo Co,Note\n";

        MockMultipartFile file = new MockMultipartFile(
                "file", "contacts.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        ContactService service = new ContactService(contactRepo, userRepo);
        ContactImportResult result = service.importCsv(1L, file);

        assertThat(result.rowsProcessed()).isEqualTo(4);
        assertThat(result.importedCount()).isEqualTo(2);
        assertThat(result.duplicateCount()).isEqualTo(1);
        assertThat(result.skippedCount()).isEqualTo(1);

        assertThat(saved).hasSize(2);
        assertThat(saved.get(0).getName()).isEqualTo("Sharma, Rahul");
        assertThat(saved.get(0).getPhone()).isEqualTo("+919876543210");
        assertThat(saved.get(0).getEmail()).isEqualTo("rahul@example.com");
        assertThat(saved.get(0).getCompany()).isEqualTo("Acme \"Pro\", Inc.");
        assertThat(saved.get(0).getNotes()).isEqualTo("Line 1\nLine 2");

        assertThat(saved.get(1).getName()).isEqualTo("Unnamed Contact");
        assertThat(saved.get(1).getPhone()).isEqualTo("+919111111111");
    }
}
