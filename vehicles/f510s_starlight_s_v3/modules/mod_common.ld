ENTRY(mod_entry)

SECTIONS
{
    . = 0x00000000;

    .text : {
        KEEP(*(.mod_entry))
        *(.text .text.*)
        . = ALIGN(4);
    }

    .rodata : {
        *(.rodata .rodata.*)
        . = ALIGN(4);
    }

    .data : {
        *(.data .data.*)
        . = ALIGN(4);
    }

    _wmod_image_end = .;

    .bss (NOLOAD) : {
        *(.bss .bss.* COMMON)
        . = ALIGN(16);
    }

    _wmod_mem_end = .;

    /DISCARD/ : {
        *(.ARM.exidx* .ARM.extab*)
        *(.comment .note* .eh_frame* .interp .dynamic .dynsym .dynstr .hash .gnu.hash .got* .plt*)
    }
}
