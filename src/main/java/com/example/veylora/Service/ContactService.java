package com.example.veylora.Service;

import com.example.veylora.Model.Contact;
import com.example.veylora.Model.User;
import com.example.veylora.Repository.ContactRepository;
import com.example.veylora.Repository.UserRepository;
import com.example.veylora.dto.ContactImportResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ContactService {

    private final ContactRepository contactRepository;
    private final UserRepository userRepository;

    public ContactService(ContactRepository contactRepository,
                          UserRepository userRepository) {
        this.contactRepository = contactRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public Contact createContact(Long userId, Contact request) {
        validate(request);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        Contact contact = new Contact();
        contact.setName(normalizeText(request.getName()));
        contact.setPhone(normalizePhone(request.getPhone()));
        contact.setEmail(normalizeEmail(request.getEmail()));
        contact.setCompany(normalizeText(request.getCompany()));
        contact.setNotes(request.getNotes());
        contact.setUser(user);

        return contactRepository.save(contact);
    }

    @Transactional(readOnly = true)
    public List<Contact> getContacts(Long userId, String query) {
        List<Contact> contacts = contactRepository.findByUser_Id(userId);
        if (query == null || query.isBlank()) {
            return contacts;
        }
        String normalized = query.trim().toLowerCase();
        return contacts.stream()
                .filter(contact ->
                        contains(contact.getName(), normalized)
                                || contains(contact.getPhone(), normalized)
                                || contains(contact.getEmail(), normalized)
                                || contains(contact.getCompany(), normalized))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<Contact> getContacts(Long userId) {
        return getContacts(userId, null);
    }

    @Transactional(readOnly = true)
    public Contact getContact(Long userId, Long contactId) {
        return contactRepository.findByIdAndUser_Id(contactId, userId)
                .orElseThrow(() -> new IllegalArgumentException("Contact not found"));
    }

    @Transactional
    public Contact updateContact(Long userId, Long contactId, Contact request) {
        validate(request);
        Contact contact = getContact(userId, contactId);

        contact.setName(normalizeText(request.getName()));
        contact.setPhone(normalizePhone(request.getPhone()));
        contact.setEmail(normalizeEmail(request.getEmail()));
        contact.setCompany(normalizeText(request.getCompany()));
        contact.setNotes(request.getNotes());

        return contactRepository.save(contact);
    }

    @Transactional
    public void deleteContact(Long userId, Long contactId) {
        Contact contact = getContact(userId, contactId);
        contactRepository.delete(contact);
    }

    @Transactional(readOnly = true)
    public List<Contact> searchByName(Long userId, String name) {
        return contactRepository
                .findByUser_IdAndNameContainingIgnoreCase(userId, name);
    }

    @Transactional
    public ContactImportResult importCsv(Long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("CSV file is required");
        }

        List<Contact> existingContacts = contactRepository.findByUser_Id(userId);
        Set<String> existingPhones = java.util.Collections.newSetFromMap(new HashMap<>());
        Set<String> existingEmails = java.util.Collections.newSetFromMap(new HashMap<>());
        for (Contact contact : existingContacts) {
            String p = normalizePhone(contact.getPhone());
            if (p != null) existingPhones.add(p);
            String e = normalizeEmail(contact.getEmail());
            if (e != null) existingEmails.add(e);
        }

        int importedCount = 0;
        int duplicateCount = 0;
        int skippedCount = 0;
        int rowsProcessed = 0;

        String content;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            content = reader.lines().collect(Collectors.joining(System.lineSeparator()));
        } catch (IOException e) {
            throw new IllegalArgumentException("Unable to read the uploaded CSV file", e);
        }

        List<String> lines = splitCsvLines(content);
        if (lines.size() < 2) {
            throw new IllegalArgumentException("CSV file must contain a header row and at least one contact row");
        }

        List<String> headers = parseCsvLine(lines.get(0));
        Map<String, Integer> fieldIndex = new HashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            fieldIndex.put(headers.get(i).trim().toLowerCase(), i);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        for (int index = 1; index < lines.size(); index++) {
            String line = lines.get(index).trim();
            if (line.isEmpty()) {
                continue;
            }
            rowsProcessed++;

            List<String> row = parseCsvLine(line);
            String name = getField(row, fieldIndex, "name");
            String phone = normalizePhone(getField(row, fieldIndex, "phone"));
            String email = normalizeEmail(getField(row, fieldIndex, "email"));
            String company = normalizeText(getField(row, fieldIndex, "company"));
            String notes = getField(row, fieldIndex, "notes");

            if (phone == null || phone.isBlank() || phone.length() > 20) {
                skippedCount++;
                continue;
            }

            if (name == null || name.isBlank()) {
                name = "Unnamed Contact";
            } else if (name.trim().length() > 100) {
                name = name.trim().substring(0, 100);
            }
            if (email != null && email.length() > 150) {
                email = null;
            }
            if (company != null && company.length() > 100) {
                company = company.substring(0, 100);
            }
            if (notes != null && notes.length() > 500) {
                notes = notes.substring(0, 500);
            }

            if (existingPhones.contains(phone) || (email != null && existingEmails.contains(email))) {
                duplicateCount++;
                continue;
            }

            Contact contact = new Contact();
            contact.setName(name);
            contact.setPhone(phone);
            contact.setEmail(email);
            contact.setCompany(company);
            contact.setNotes(notes);
            contact.setUser(user);
            contactRepository.save(contact);
            existingPhones.add(phone);
            if (email != null) existingEmails.add(email);
            importedCount++;
        }

        return new ContactImportResult(importedCount, duplicateCount, skippedCount, rowsProcessed);
    }

    private void validate(Contact contact) {
        if (contact.getName() == null || contact.getName().isBlank()) {
            throw new IllegalArgumentException("Contact name is required");
        }
        if (contact.getName().trim().length() > 100) {
            throw new IllegalArgumentException("Contact name exceeds the allowed length (max 100)");
        }
        String normalizedPhone = normalizePhone(contact.getPhone());
        if (normalizedPhone == null || normalizedPhone.isBlank()) {
            throw new IllegalArgumentException("Phone number is required");
        }
        if (normalizedPhone.length() > 20) {
            throw new IllegalArgumentException("Phone number exceeds the allowed length (max 20)");
        }
        if (contact.getEmail() != null && !contact.getEmail().isBlank() && contact.getEmail().trim().length() > 150) {
            throw new IllegalArgumentException("Email exceeds the allowed length (max 150)");
        }
        if (contact.getCompany() != null && contact.getCompany().trim().length() > 100) {
            throw new IllegalArgumentException("Company exceeds the allowed length (max 100)");
        }
        if (contact.getNotes() != null && contact.getNotes().length() > 500) {
            throw new IllegalArgumentException("Notes exceed the allowed length (max 500)");
        }
    }

    private boolean contains(String value, String query) {
        return value != null && value.toLowerCase().contains(query);
    }

    private String normalizeText(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizePhone(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.replaceAll("[^0-9+]", "").trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizeEmail(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed.toLowerCase();
    }

    private List<String> splitCsvLines(String content) {
        List<String> rows = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < content.length() && content.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == ',' && !inQuotes) {
                current.append('\u0000');
            } else if ((ch == '\n' || ch == '\r') && !inQuotes) {
                if (ch == '\r' && i + 1 < content.length() && content.charAt(i + 1) == '\n') {
                    i++;
                }
                rows.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        if (!current.isEmpty()) {
            rows.add(current.toString());
        }
        return rows;
    }

    private List<String> parseCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == ',' && !inQuotes) {
                values.add(current.toString().replace('\u0000', ',').trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        values.add(current.toString().trim());
        return values;
    }

    private String getField(List<String> row, Map<String, Integer> indexMap, String field) {
        Integer index = indexMap.get(field.toLowerCase());
        if (index == null || index >= row.size()) {
            return null;
        }
        return row.get(index);
    }
}
