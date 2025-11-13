#!/bin/bash
# ---------------------------------------------------------
# Ejemplos de uso del microservicio NLQ-Gateway
# Lanzar con: sh curl-examples.sh
# ---------------------------------------------------------

echo "1) Listar todas las órdenes"
curl -s -X POST http://localhost:8090/ask \
  -H "Content-Type: application/json" \
  -d '{"query":"Muéstrame todas las órdenes", "format":"json"}'
echo -e "\n-------------------------------------------------\n"

echo "2) Buscar una orden concreta por matrícula (ej. 0865FTJ)"
curl -s -X POST http://localhost:8090/ask \
  -H "Content-Type: application/json" \
  -d '{"query":"Dónde está el camión 0865FTJ", "format":"json"}'
echo -e "\n-------------------------------------------------\n"

echo "3) Contar cuántos camiones siguen en ruta"
curl -s -X POST http://localhost:8090/ask \
  -H "Content-Type: application/json" \
  -d '{"query":"¿Cuántos camiones siguen en ruta?", "format":"json"}'
echo -e "\n-------------------------------------------------\n"

echo "4) Listar órdenes en destino (en formato JSON)"
curl -s -X POST http://localhost:8090/ask \
  -H "Content-Type: application/json" \
  -d '{"query":"Órdenes en destino", "format":"json"}'
echo -e "\n-------------------------------------------------\n"

echo "5) Preguntar por un campo concreto (última latitud del camión 0865FTJ)"
curl -s -X POST http://localhost:8090/ask \
  -H "Content-Type: application/json" \
  -d '{"query":"última latitud del camión 0865FTJ", "format":"json"}'
echo -e "\n-------------------------------------------------\n"
