package com.example.veylora.Service;


import com.example.veylora.Model.Device;
import com.example.veylora.Model.SimCard;
import com.example.veylora.Repository.SimCardRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class SimCardService {

    private final SimCardRepository simCardRepository;
    private final DeviceService deviceService;

    public SimCardService(SimCardRepository simCardRepository,
                          DeviceService deviceService) {
        this.simCardRepository = simCardRepository;
        this.deviceService = deviceService;
    }

    @Transactional
    public SimCard addSimCard(Long userId, Long deviceId,
                              String label, String phoneNumber,
                              String carrier, Integer slotIndex) {
        return addSimCard(userId, deviceId, label, phoneNumber, carrier, slotIndex, null);
    }

    @Transactional
    public SimCard addSimCard(Long userId, Long deviceId,
                              String label, String phoneNumber,
                              String carrier, Integer slotIndex,
                              Integer dailyCallLimit) {

        Device device = deviceService.getDevice(userId, deviceId);

        if (device.getStatus() == Device.DeviceStatus.DISABLED) {
            throw new IllegalStateException("Cannot add a SIM to a disabled device");
        }

        validateFields(label, phoneNumber, carrier, slotIndex, dailyCallLimit);

        SimCard simCard = new SimCard();
        simCard.setLabel(label);
        simCard.setPhoneNumber(phoneNumber.trim());
        simCard.setCarrier(carrier);
        simCard.setSlotIndex(slotIndex);
        simCard.setDailyCallLimit(dailyCallLimit);
        simCard.setStatus(SimCard.SimStatus.ACTIVE);
        simCard.setDevice(device);

        return simCardRepository.save(simCard);
    }

    @Transactional(readOnly = true)
    public List<SimCard> getDeviceSimCards(Long userId, Long deviceId) {
        // Confirms that this device belongs to the requesting user.
        deviceService.getDevice(userId, deviceId);
        return simCardRepository.findByDevice_Id(deviceId);
    }

    @Transactional(readOnly = true)
    public SimCard getSimCard(Long userId, Long deviceId, Long simCardId) {
        // First verify device ownership.
        deviceService.getDevice(userId, deviceId);

        return simCardRepository.findByIdAndDevice_Id(simCardId, deviceId)
                .orElseThrow(() -> new IllegalArgumentException("SIM card not found"));
    }

    @Transactional
    public SimCard updateSimStatus(Long userId, Long deviceId,
                                   Long simCardId, SimCard.SimStatus status) {
        if (status == null) {
            throw new IllegalArgumentException("SIM status is required");
        }

        SimCard simCard = getSimCard(userId, deviceId, simCardId);
        simCard.setStatus(status);

        return simCardRepository.save(simCard);
    }

    @Transactional
    public SimCard updateSimCard(Long userId, Long deviceId, Long simCardId,
                                 String label, String phoneNumber,
                                 String carrier, Integer slotIndex,
                                 Integer dailyCallLimit) {
        SimCard simCard = getSimCard(userId, deviceId, simCardId);

        validateFields(label, phoneNumber, carrier, slotIndex, dailyCallLimit);

        simCard.setLabel(label);
        simCard.setPhoneNumber(phoneNumber.trim());
        simCard.setCarrier(carrier);
        simCard.setSlotIndex(slotIndex);
        simCard.setDailyCallLimit(dailyCallLimit);

        return simCardRepository.save(simCard);
    }

    @Transactional
    public void deleteSimCard(Long userId, Long deviceId, Long simCardId) {
        SimCard simCard = getSimCard(userId, deviceId, simCardId);
        simCardRepository.delete(simCard);
    }

    private static void validateFields(String label, String phoneNumber,
                                       String carrier, Integer slotIndex,
                                       Integer dailyCallLimit) {
        if (label != null && label.length() > 100) {
            throw new IllegalArgumentException("SIM label exceeds the allowed length (max 100)");
        }
        if (phoneNumber == null || phoneNumber.isBlank()) {
            throw new IllegalArgumentException("Phone number is required");
        }
        if (phoneNumber.trim().length() > 20) {
            throw new IllegalArgumentException("Phone number exceeds the allowed length (max 20)");
        }
        if (carrier != null && carrier.length() > 100) {
            throw new IllegalArgumentException("Carrier exceeds the allowed length (max 100)");
        }
        if (slotIndex != null && slotIndex < 0) {
            throw new IllegalArgumentException("SIM slot index cannot be negative");
        }
        if (dailyCallLimit != null && dailyCallLimit < 0) {
            throw new IllegalArgumentException("Daily call limit cannot be negative");
        }
    }
}