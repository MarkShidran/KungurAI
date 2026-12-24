#include "usb_msc.h"
#include "capsule_bsp.h"
#include "driver/usb_serial_jtag.h"
#include "esp_attr.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "tinyusb.h"
#include "tusb.h"
#include <stdatomic.h>
#include <string.h>

static sdmmc_card_t *card;
static atomic_bool ejected;
static atomic_uint eject_ms;
static DMA_ATTR uint8_t sector[512];

bool usb_msc_start(void)
{
    if (!usb_serial_jtag_is_connected()) {
        ESP_LOGE("msc", "USB Serial/JTAG host not connected");
        return false;
    }
    if (!capsule_sd_unmount()) {
        ESP_LOGE("msc", "Failed to unmount SD filesystem");
        return false;
    }
    card = capsule_sd_raw_open();
    if (!card) {
        ESP_LOGE("msc", "Failed to open raw SD card");
        return false;
    }
    if (card->csd.sector_size != sizeof(sector)) {
        ESP_LOGE("msc", "Unsupported SD sector size: %u", (unsigned)card->csd.sector_size);
        capsule_sd_raw_close(card);
        card = NULL;
        return false;
    }

    const tinyusb_config_t usb = {0};
    ejected = false;
    esp_err_t err = tinyusb_driver_install(&usb);
    if (err == ESP_OK) return true;
    ESP_LOGE("msc", "tinyusb_driver_install failed: %s", esp_err_to_name(err));
    capsule_sd_raw_close(card);
    card = NULL;
    return false;
}

bool usb_msc_can_exit(void)
{
    return ejected && (uint32_t)(esp_timer_get_time() / 1000) - eject_ms >= 150;
}

void usb_msc_stop(void)
{
    if (!card) return;
    if (tinyusb_driver_uninstall() != ESP_OK) capsule_reboot();
    capsule_sd_raw_close(card);
    card = NULL;
}

void tud_msc_inquiry_cb(uint8_t lun, uint8_t vendor[8], uint8_t product[16], uint8_t rev[4])
{
    (void)lun;
    memcpy(vendor, "KungurAI", 8);
    memcpy(product, "KUNGUR_AI       ", 16);
    memcpy(rev, "0.1 ", 4);
}

bool tud_msc_test_unit_ready_cb(uint8_t lun)
{
    if (card && !ejected) return true;
    tud_msc_set_sense(lun, SCSI_SENSE_NOT_READY, 0x3a, 0);
    return false;
}

void tud_msc_capacity_cb(uint8_t lun, uint32_t *blocks, uint16_t *block_size)
{
    (void)lun;
    *blocks = card ? card->csd.capacity : 0;
    *block_size = sizeof(sector);
}

bool tud_msc_start_stop_cb(uint8_t lun, uint8_t condition, bool start, bool load_eject)
{
    (void)lun;
    (void)condition;
    if (load_eject && !start) {
        eject_ms = esp_timer_get_time() / 1000;
        ejected = true;
    }
    // Keep the medium offline after eject, including unsolicited probes from the host.
    return !(ejected && start);
}

static int32_t transfer(uint8_t lun, uint32_t lba, uint32_t offset, void *buffer, uint32_t size, bool write)
{
    if (!tud_msc_test_unit_ready_cb(lun)) return -1;
    uint64_t position = (uint64_t)lba * sizeof(sector) + offset;
    if (position + size > (uint64_t)card->csd.capacity * sizeof(sector)) {
        tud_msc_set_sense(lun, SCSI_SENSE_ILLEGAL_REQUEST, 0x21, 0);
        return -1;
    }

    uint8_t *bytes = buffer;
    uint32_t left = size;
    while (left) {
        size_t sector_number = position / sizeof(sector);
        size_t start = position % sizeof(sector);
        size_t length = sizeof(sector) - start;
        if (length > left) length = left;
        if ((!write || length != sizeof(sector)) &&
            sdmmc_read_sectors(card, sector, sector_number, 1) != ESP_OK) goto io_error;
        if (write) {
            memcpy(sector + start, bytes, length);
            if (sdmmc_write_sectors(card, sector, sector_number, 1) != ESP_OK) goto io_error;
        } else {
            memcpy(bytes, sector + start, length);
        }
        bytes += length;
        position += length;
        left -= length;
    }
    return size;
io_error:
    tud_msc_set_sense(lun, SCSI_SENSE_MEDIUM_ERROR, write ? 0x0c : 0x11, 0);
    return -1;
}

int32_t tud_msc_read10_cb(uint8_t lun, uint32_t lba, uint32_t offset, void *buffer, uint32_t size)
{
    return transfer(lun, lba, offset, buffer, size, false);
}

int32_t tud_msc_write10_cb(uint8_t lun, uint32_t lba, uint32_t offset, uint8_t *buffer, uint32_t size)
{
    return transfer(lun, lba, offset, buffer, size, true);
}

int32_t tud_msc_scsi_cb(uint8_t lun, const uint8_t cmd[16], void *buffer, uint16_t size)
{
    (void)buffer;
    (void)size;
    if (cmd[0] == 0x35) return 0; // SYNCHRONIZE CACHE: every WRITE waits for the card.
    tud_msc_set_sense(lun, SCSI_SENSE_ILLEGAL_REQUEST, 0x20, 0);
    return -1;
}
