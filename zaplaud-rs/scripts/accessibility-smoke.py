#!/usr/bin/env python3
"""Certifica nomes e papéis AT-SPI numa sessão D-Bus privada, inclusive em CI headless."""
import argparse
import ctypes as C
import ctypes.util
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

spec = importlib.util.spec_from_file_location('keyboard', Path(__file__).with_name('keyboard-smoke.py'))
keyboard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(keyboard)


class Tree:
    def __init__(self):
        library = ctypes.util.find_library('atspi')
        if not library:
            raise RuntimeError('libatspi indisponível; acessibilidade não verificada')
        self.atspi = C.CDLL(library)
        signatures = {
            'atspi_init': ([], C.c_int),
            'atspi_get_desktop': ([C.c_int], C.c_void_p),
            'atspi_accessible_get_child_count': ([C.c_void_p, C.c_void_p], C.c_int),
            'atspi_accessible_get_child_at_index': ([C.c_void_p, C.c_int, C.c_void_p], C.c_void_p),
            'atspi_accessible_get_name': ([C.c_void_p, C.c_void_p], C.c_void_p),
            'atspi_accessible_get_description': ([C.c_void_p, C.c_void_p], C.c_void_p),
            'atspi_accessible_get_role_name': ([C.c_void_p, C.c_void_p], C.c_void_p),
            'atspi_accessible_get_text_iface': ([C.c_void_p], C.c_void_p),
            'atspi_text_get_text': ([C.c_void_p, C.c_int, C.c_int, C.c_void_p], C.c_void_p),
        }
        for name, (arguments, result) in signatures.items():
            function = getattr(self.atspi, name)
            function.argtypes = arguments
            function.restype = result
        self.glib = C.CDLL(ctypes.util.find_library('glib-2.0'))
        self.glib.g_free.argtypes = [C.c_void_p]
        self.objects = C.CDLL(ctypes.util.find_library('gobject-2.0'))
        self.objects.g_object_unref.argtypes = [C.c_void_p]
        assert self.atspi.atspi_init() == 0, 'Falha ao iniciar AT-SPI'

    def snapshot(self):
        result = []
        def string(function, node):
            pointer = function(node, None)
            if not pointer:
                return ''
            text = C.string_at(pointer).decode('utf-8', errors='replace')
            self.glib.g_free(pointer)
            return text
        def walk(node, depth=0):
            if not node or depth > 30:
                return
            result.append({'role': string(self.atspi.atspi_accessible_get_role_name, node),
                           'name': string(self.atspi.atspi_accessible_get_name, node),
                           'description': string(self.atspi.atspi_accessible_get_description, node)})
            if result[-1]['role'] == 'entry':
                interface = self.atspi.atspi_accessible_get_text_iface(node)
                if interface:
                    pointer = self.atspi.atspi_text_get_text(interface, 0, -1, None)
                    if pointer:
                        result[-1]['value'] = C.string_at(pointer).decode('utf-8', errors='replace')
                        self.glib.g_free(pointer)
            for index in range(max(0, self.atspi.atspi_accessible_get_child_count(node, None))):
                child = self.atspi.atspi_accessible_get_child_at_index(node, index, None)
                if child:
                    walk(child, depth + 1)
                    self.objects.g_object_unref(child)
        walk(self.atspi.atspi_get_desktop(0))
        return result

    def require(self, predicate, label):
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            nodes = self.snapshot()
            if predicate(nodes):
                return nodes
            time.sleep(.25)
        raise AssertionError(f'{label}: {nodes!r}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', required=True)
    parser.add_argument('--display', default='localhost:89')
    parser.add_argument('--port', type=int, default=14789)
    parser.add_argument('--theme', choices=['light', 'dark'], default='light')
    parser.add_argument('--composer-gestures', action='store_true')
    parser.add_argument('--inside-bus', action='store_true', help=argparse.SUPPRESS)
    args = parser.parse_args()
    if not args.inside_bus:
        with tempfile.TemporaryDirectory(prefix='zaplaud-atspi-session-') as home:
            env = dict(os.environ, HOME=home, XDG_CONFIG_HOME=home + '/config',
                       XDG_DATA_HOME=home + '/data', XDG_CACHE_HOME=home + '/cache')
            return subprocess.call(['dbus-run-session', '--', sys.executable, __file__,
                                    '--binary', str(Path(args.binary).resolve()), '--display', args.display,
                                    '--port', str(args.port), '--theme', args.theme, '--inside-bus']
                                   + (['--composer-gestures'] if args.composer_gestures else []), env=env)
    subprocess.run(['gdbus', 'call', '--session', '--dest', 'org.a11y.Bus',
                    '--object-path', '/org/a11y/bus', '--method', 'org.freedesktop.DBus.Properties.Set',
                    'org.a11y.Status', 'IsEnabled', '<true>'], check=True)
    candidates = ['/usr/lib/at-spi2-registryd', '/usr/libexec/at-spi2-registryd', '/usr/lib/at-spi2-core/at-spi2-registryd']
    registry_path = next((path for path in candidates if Path(path).exists()), None)
    if not registry_path:
        raise RuntimeError('at-spi2-registryd indisponível; instale at-spi2-core no runner')
    registry = subprocess.Popen([registry_path], env=dict(os.environ, DISPLAY=args.display), stdout=subprocess.DEVNULL)
    session = None
    result = {}
    try:
        tree = Tree()
        session = keyboard.Session(args.binary, args.display, args.port, args.theme)
        def labels(*required):
            return lambda nodes: all(any(node['name'] == label for node in nodes) for label in required)
        result['login'] = tree.require(labels('Zaplaud', 'Endereço do servidor', 'Usuário', 'Senha', 'Entrar'), 'Login sem nomes')
        session.login()
        if not args.composer_gestures:
            result['list'] = tree.require(lambda nodes: any(node['role'] == 'list item' and 'parado' in node['name'] for node in nodes), 'Linha sem título/estado')
            keyboard.command(session.fixture, 'reply fixture:claude')
            result['unread'] = tree.require(lambda nodes: any(node['role'] == 'list item' and 'parado' in node['name'] and 'não lida' in node['name'] for node in nodes), 'Linha sem título/estado/não lidas')
        d = session.desktop
        session.open_omp()
        result['conversation'] = tree.require(
            lambda nodes: any('Resposta OMP fictícia' in node['name'] for node in nodes)
            and any(node['role'] == 'entry' and node['name'] == 'Mensagem' for node in nodes)
            and any(node['role'] == 'button' and node['name'] == 'Parar agente' for node in nodes)
            and any(node['name'] == 'Anexar arquivos (até 5)' and '60%' in node['description'] for node in nodes),
            'Bolhas/compositor OMP sem texto, ação de parada ou descrição de contexto',
        )
        if args.composer_gestures:
            d.click(650, 728)
            keyboard.type_text(d, 'teste')
            result['send-stop'] = tree.require(
                lambda nodes: any(node['role'] == 'button' and node['name'] == 'Enviar'
                                  and node['description'] == 'Parar agente' for node in nodes),
                'Ação secundária de parada sem descrição',
            )
            keyboard.composer_pointer(d, 395, button=3)
            result['shake'] = tree.require(
                lambda nodes: any('60% (120 mil de 200 mil tokens)' in node['name'] for node in nodes)
                and labels('Cancelar', 'Confirmar')(nodes),
                'Confirmação de shake sem dados de contexto ou ações',
            )
            print(json.dumps({'passed': list(result), 'theme': args.theme}))
            return 0
        result['task-progress'] = tree.require(
            lambda nodes: any(node['role'] == 'button' and node['name'] == '1/4 · Montar a maquete' for node in nodes),
            'Progresso das tarefas sem nome ou ação',
        )
        d.click(650, 32)
        # As tarefas deslocam os identificadores para fora da área visível da folha.
        d.x.XWarpPointer(d.d, 0, d.mapped()[0], 0, 0, 0, 0, 810, 470)
        for _ in range(4):
            for pressed in (1, 0):
                d.xt.XTestFakeButtonEvent(d.d, 5, pressed, 0)
        d.x.XSync(d.d, 0)
        result['info'] = tree.require(
            lambda nodes: any(node['role'] == 'panel' and node['name'] == 'Davi Fictício' for node in nodes)
            and labels('Identificadores / Técnico')(nodes)
            and any(node['role'] == 'button' and node['name'] == 'Copiar' for node in nodes),
            'Informações sem título/controles',
        )
        result['tasks'] = tree.require(
            lambda nodes: any(node['role'] == 'progress bar' and node['name'] == '1 de 4' for node in nodes)
            and labels(
                'Tarefas', 'Preparação', 'Execução',
                'Conferir materiais, Concluída', 'Recortar molde alternativo, Abandonada',
                'Montar a maquete, Em andamento', 'Pintar a maquete, Pendente',
                'Fotografar a maquete, Pendente',
            )(nodes),
            'Folha sem progresso, fases ou estados das tarefas',
        )
        d.key('Escape')
        session.open_conversation_menu()
        d.click(990, 328)
        result['aside'] = tree.require(lambda nodes: any(node['role'] == 'panel' and node['name'] == 'Bate-papo paralelo' for node in nodes) and any(node['role'] == 'entry' and 'Pergunta' in node['name'] for node in nodes), 'Aside sem título/campo')
        d.key('Escape')
        keyboard.command(session.fixture, 'permission fixture:omp bash')
        time.sleep(.5)
        d.click(1024, 32)
        result['permission'] = tree.require(lambda nodes: any('echo fixture' in node.get('value', '') for node in nodes) and any('Permitir' in node['name'] for node in nodes), 'Permissão sem comando/controles')
        d.key('Escape')
        d.click(328, 36)
        d.click(375, 88)
        result['settings'] = tree.require(lambda nodes: any(node['role'] == 'radio button' and node['name'] for node in nodes) and any('Configurações' in node['name'] for node in nodes), 'Configurações sem controles')
        keyboard.scroll_roles(d)
        d.click(170, 291)
        result['role-dialog'] = tree.require(lambda nodes: any(node['role'] == 'panel' and 'Task' in node['name'] for node in nodes) and any(node['role'] == 'entry' and 'provedor/modelo' in node['name'] for node in nodes), 'Papel sem título/campo de modelo')
        d.key('Escape')
        tree.require(lambda nodes: not any(node['role'] == 'entry' and 'provedor/modelo' in node['name'] for node in nodes), 'Diálogo de papel não fechou')
        d.key('Escape')
        tree.require(lambda nodes: not any(node['name'] == 'Configurações' for node in nodes), 'Configurações não fecharam')
        d.key('Escape')
        result['cast'] = tree.require(
            lambda nodes: any(node['role'] == 'button' and node['name'] == 'Chamar contato' for node in nodes)
            and not any(node['role'] == 'entry' and node['name'] == 'Mensagem' for node in nodes),
            'Conversa não fechou ou botão Chamar contato sem nome acessível',
        )
        path = Path('/tmp/zaplaud-rs-certify-accessibility.json')
        path.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
        print(json.dumps({'passed': list(result), 'evidence': str(path)}))
    finally:
        if session:
            session.close()
        registry.terminate()
        registry.wait(timeout=10)
    return 0


if __name__ == '__main__':
    sys.exit(main())
