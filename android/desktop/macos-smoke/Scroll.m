// Carregado só pelo consumo.sh (DYLD_INSERT_LIBRARIES + ZAPLAUD_CONSUMO=1): repouso, rolagem e minimizar em horários fixos.
#import <Cocoa/Cocoa.h>

static NSWindow *target;

static void after(double seconds, dispatch_block_t block) {
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(seconds * NSEC_PER_SEC)), dispatch_get_main_queue(), block);
}

static void scroll(int ticks) {
    if (ticks <= 0) { fprintf(stderr, "consumo rolagem-fim\n"); return; }
    // Evento sem janela: locationInWindow vira a posição do CGEvent com y invertido, então mire o centro da janela.
    NSRect frame = target.frame;
    CGFloat screenHeight = NSScreen.screens.firstObject.frame.size.height;
    int delta = (ticks / 120) % 2 ? 60 : -60;
    CGEventRef cg = CGEventCreateScrollWheelEvent(NULL, kCGScrollEventUnitPixel, 1, delta);
    CGEventSetLocation(cg, CGPointMake(NSMidX(frame), screenHeight - NSMidY(frame)));
    NSEvent *event = [NSEvent eventWithCGEvent:cg];
    CFRelease(cg);
    [target sendEvent:event];
    after(1.0 / 60, ^{ scroll(ticks - 1); });
}

static void waitWindow(void) {
    for (NSWindow *w in NSApp.windows)
        if (w.visible && w.styleMask & NSWindowStyleMaskResizable && w.frame.size.width >= 600) target = w;
    if (!target) { after(0.5, ^{ waitWindow(); }); return; }
    fprintf(stderr, "consumo janela %.0fx%.0f\n", target.frame.size.width, target.frame.size.height);
    double start = atof(getenv("ZAPLAUD_CONSUMO_ROLAR") ?: "100");
    after(start, ^{ fprintf(stderr, "consumo rolagem-inicio\n"); scroll(20 * 60); });
    // ZAPLAUD_CONSUMO_FECHAR=1: fecha a janela (o app segue vivo no macOS) em vez de minimizar.
    BOOL fechar = getenv("ZAPLAUD_CONSUMO_FECHAR") != NULL;
    after(start + 30, ^{
        if (fechar) [target performClose:nil]; else [target miniaturize:nil];
        fprintf(stderr, "consumo escondido\n");
    });
    // Fechada: 90 s depois manda a si mesmo o evento de reabrir (o que o clique no Dock envia).
    if (fechar) after(start + 120, ^{
        pid_t pid = getpid();
        NSAppleEventDescriptor *me = [NSAppleEventDescriptor descriptorWithDescriptorType:typeKernelProcessID
            bytes:&pid length:sizeof(pid)];
        NSAppleEventDescriptor *event = [NSAppleEventDescriptor appleEventWithEventClass:kCoreEventClass
            eventID:kAEReopenApplication targetDescriptor:me returnID:kAutoGenerateReturnID transactionID:kAnyTransactionID];
        [event sendEventWithOptions:NSAppleEventSendNoReply timeout:5 error:nil];
        after(5, ^{
            int visible = 0;
            for (NSWindow *w in NSApp.windows) if (w.visible && w.frame.size.width >= 600) visible++;
            fprintf(stderr, "consumo reaberto janelas=%d\n", visible);
        });
    });
}

__attribute__((constructor)) static void start(void) {
    if (!getenv("ZAPLAUD_CONSUMO")) return;
    after(1.0, ^{ waitWindow(); });
}
