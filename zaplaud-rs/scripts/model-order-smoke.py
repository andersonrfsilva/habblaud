#!/usr/bin/env python3
"""Verifica a ordem do seletor de modelos (provedor/preço) pelo Zaplaud real, sob Xvfb, com a fixture."""
import importlib.util
import os
from pathlib import Path
import sys
import time
from urllib.parse import urlparse

spec = importlib.util.spec_from_file_location('keyboard', Path(__file__).with_name('keyboard-smoke.py'))
keyboard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(keyboard)


def run(binary):
    session = keyboard.Session(binary, os.environ['DISPLAY'], 0, 'light')
    d = session.desktop
    wait = keyboard.smoke.wait_for
    shots = os.environ.get('MODEL_SHOTS')

    def shot(name):
        if shots:
            d.image().save(f'{shots}/{name}.png')

    try:
        d.fill(167, f'http://127.0.0.1:{urlparse(session.fixture.ready["url"]).port}')
        d.fill(243, 'android-test')
        d.fill(319, 'android-test')
        login = d.image().getpixel((2, 2))
        d.click(550, 383)
        wait(lambda: d.image().getpixel((2, 2)) != login, 'Confirmação HTTP não apareceu')
        d.click(760, 432)
        palette = keyboard.smoke.palette('light')
        wait(lambda: d.image().getpixel((550, 320)) == palette['surfaceContainerHigh'],
             'Oferta de notificações não apareceu')
        d.click(574, 401)
        wait(lambda: d.image().getpixel((2, 2)) == palette['surface'], 'Lista não abriu')
        keyboard.command(session.fixture, 'omp-model-prices')
        d.click(150, 240)  # Davi Fictício: o agente omp da fixture
        time.sleep(2)
        session.open_conversation_menu()
        d.click(1000, 232)

        def grouped():
            # Ordem por provedor: o título "Anthropic" (cor primária) abre a lista logo abaixo da dica de preço.
            colors = d.image().crop((786, 240, 860, 256)).getcolors(4096) or []
            return any(color == palette['primary'] for _, color in colors)

        def order(x, expected, label):
            d.click(x, 200)
            wait(lambda: grouped() == expected, label, 5)

        wait(grouped, 'Seletor de modelos não abriu agrupado por provedor')
        order(1000, False, 'Preço não reordenou a lista com a conversa ao vivo')
        order(850, True, 'Provedor não reagrupou a lista')
        # O fluxo da conversa termina (404 na reconexão), como no agente Command Code do dono; o menu continua aberto.
        keyboard.command(session.fixture, 'end-stream fixture:omp')
        time.sleep(4)
        shot('1-ended')
        order(1000, False, 'Preço não reordenou a lista depois que o fluxo da conversa terminou')
        shot('2-price')
        print('Seletor de modelos: Preço e Provedor reordenam, inclusive com o fluxo da conversa encerrado.')
    finally:
        session.close()


if __name__ == '__main__':
    run(sys.argv[1])
