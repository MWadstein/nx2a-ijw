# Xenoblade Chronicles 2 – Nintendo Switch 2 Edition (0400E95004038001): the rewriter's patches of this game's own builds.
# dm/tools/patch_nso.py loads every profile's patches.py and applies those of a module's NSO build ID; CUTS as described there ("Registered patches").
CUTS = {
  # Xenoblade Chronicles 2 – Nintendo Switch 2 Edition 3.0.1 main. The task-wait function (main+0xbceec0, called from main+0xbd2118 / main+0xbd2158)
  # polls the task list and pumps subsystems (vtable +0x48 at main+0xbcf230) while yielding through nn::os::YieldThread (PLT main+0xbef3b0) in three
  # loops (main+0xbceff0, main+0xbcf064, main+0xbcf2c8). Because the pump loop mutates registers on each iteration, the host's yield back-off takes
  # every yield for progress and never sleeps: on the Odin 3 the main thread yielded ~52,721 times a second (yield watchdog at sdk+0x109ede0),
  # burning ~42% of a core and adding heat. Each yield becomes nn::os::SleepThread(131 µs) through a helper in the alignment padding after
  # main+0xbcf3a0's retab (main+0xbcf3a4, 12 bytes of zeros, reached from nowhere else).
  '8bef68ed1eebc24bf7278040e63b83f6': [
    (0xbcf3a4, '0000000000000000', '4000a0d2967c0014', 'task wait sleep helper (padding): movz x0,#0x2,lsl #16 (131,072 ns); b nn::os::SleepThread (PLT main+0xbee600)'),
    (0xbceff0, 'f0800094', 'ed000094', 'task wait (one task): bl YieldThread (PLT main+0xbef3b0) → bl main+0xbcf3a4 (the sleep helper)'),
    (0xbcf064, 'd3800094', 'd0000094', 'task wait (with pump): bl YieldThread (PLT main+0xbef3b0) → bl main+0xbcf3a4 (the sleep helper)'),
    (0xbcf2c8, '3a800094', '37000094', 'task wait (all tasks): bl YieldThread (PLT main+0xbef3b0) → bl main+0xbcf3a4 (the sleep helper)'),
  ],
}
