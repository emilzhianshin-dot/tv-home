#!/usr/bin/env python3
"""Интерактивная проверка собственного телевизора через Android Platform-Tools."""

import argparse
import ipaddress
import re
import shutil
import subprocess
import sys


def endpoint(value):
    address, separator, port = value.rpartition(":")
    if not separator or not port.isascii() or not port.isdecimal() or not 1 <= int(port) <= 65535:
        raise argparse.ArgumentTypeError("Укажите IPv4:порт.")
    try:
        ipaddress.IPv4Address(address)
    except ValueError as error:
        raise argparse.ArgumentTypeError("Укажите IPv4-адрес телевизора.") from error
    return f"{address}:{int(port)}"


def main():
    parser = argparse.ArgumentParser(description="Сопряжение и чтение списка системных пакетов телевизора.")
    transport = parser.add_mutually_exclusive_group(required=True)
    transport.add_argument("--connect", type=endpoint, metavar="IP:ПОРТ", help="Сетевой ADB")
    transport.add_argument("--usb", action="store_true", help="Подключение по USB")
    parser.add_argument("--pair", type=endpoint, metavar="IP:ПОРТ", help="Сопряжение по отдельному порту")
    args = parser.parse_args()
    if args.pair and args.usb:
        parser.error("Сопряжение с кодом применяется только к беспроводной отладке.")

    adb = shutil.which("adb")
    if not adb:
        parser.error("Добавьте adb из Android Platform-Tools в PATH.")

    def invoke(*arguments, capture=False):
        result = subprocess.run([adb, *arguments], check=True, timeout=60, text=True,
                                stdout=subprocess.PIPE if capture else None)
        return result.stdout.strip() if capture else ""

    try:
        if args.pair:
            print("Введите код сопряжения из меню телевизора по запросу adb.", flush=True)
            invoke("pair", args.pair)
        if args.connect:
            invoke("connect", args.connect)
            target = ("-s", args.connect)
        else:
            target = ("-d",)
        if invoke(*target, "get-state", capture=True) != "device":
            raise RuntimeError("Устройство пока не авторизовано.")
        model = invoke(*target, "shell", "getprop", "ro.product.model", capture=True)
        print(f"Подключено: {model}")
        packages = invoke(*target, "shell", "pm", "list", "packages", "-s", capture=True)
        names = sorted(re.findall(r"^package:([A-Za-z0-9_][A-Za-z0-9_.]*)$", packages, re.MULTILINE))
        if not names:
            raise RuntimeError("Телевизор не вернул список системных пакетов.")
        print(f"Системные пакеты ({len(names)})")
        for name in names:
            print(name)
    except (subprocess.SubprocessError, RuntimeError) as error:
        print(f"Проверка не завершена: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
