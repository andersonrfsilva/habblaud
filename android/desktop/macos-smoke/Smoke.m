// Carregado só pelo smoke.sh (DYLD_INSERT_LIBRARIES + ZAPLAUD_SMOKE=1): exercita a janela como o usuário faria.
#import <Cocoa/Cocoa.h>

static NSWindow *target;

static void after(double seconds, dispatch_block_t block) {
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(seconds * NSEC_PER_SEC)), dispatch_get_main_queue(), block);
}

static void report(const char *step) {
    NSRect f = target.frame;
    BOOL full = (target.styleMask & NSWindowStyleMaskFullScreen) != 0;
    fprintf(stderr, "smoke %s full=%d frame=%.0fx%.0f\n", step, full, f.size.width, f.size.height);
}

static void step(int n) {
    switch (n) {
        case 0: [target toggleFullScreen:nil]; break;
        case 1: report("entrou"); if (!(target.styleMask & NSWindowStyleMaskFullScreen)) { fprintf(stderr, "smoke falhou: tela cheia\n"); return; }
                [target toggleFullScreen:nil]; break;
        case 2: report("saiu"); [target zoom:nil]; break;
        case 3: report("zoom"); [target zoom:nil]; break;
        case 4: report("zoom-volta"); [target setFrame:NSMakeRect(80, 80, 900, 640) display:YES]; break;
        case 5: report("redimensionou"); [target miniaturize:nil]; break;
        case 6: [target deminiaturize:nil]; break;
        case 7: report("restaurou"); fprintf(stderr, "smoke ok\n"); return;
    }
    after(n == 0 || n == 1 ? 3.0 : 1.5, ^{ step(n + 1); });
}

static void waitWindow(void) {
    for (NSWindow *w in NSApp.windows)
        if (w.visible && w.styleMask & NSWindowStyleMaskResizable && w.frame.size.width >= 600) target = w;
    if (!target) { after(0.5, ^{ waitWindow(); }); return; }
    [NSApp activateIgnoringOtherApps:YES];
    [target makeKeyAndOrderFront:nil];
    report("pronto");
    after(2.0, ^{ step(0); });
}

__attribute__((constructor)) static void start(void) {
    if (!getenv("ZAPLAUD_SMOKE")) return;
    after(3.0, ^{ waitWindow(); });
}
