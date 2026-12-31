ENTRY(hook_ncmlog_init)

SECTIONS
{
    . = 0x20289000;

    .text : {
        KEEP(*(.entry))
        *(.text .text.*)
        *(.rodata .rodata.*)
        . = ALIGN(4);
    }

    _rx_end = .;

    /DISCARD/ : {
        *(.ARM.exidx* .ARM.extab*)
        *(.comment .note* .eh_frame* .interp .dynamic .dynsym .dynstr .hash .gnu.hash .rel* .got* .plt*)
    }
}

ASSERT(_rx_end <= 0x2028C000, "RX code exceeds 12 KiB region");
