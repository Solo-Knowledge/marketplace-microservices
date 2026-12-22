{{/* Labels shared by every object; the argument is the component name. */}}
{{- define "marketplace.labels" -}}
app.kubernetes.io/name: {{ . }}
app.kubernetes.io/part-of: marketplace
{{- end }}

{{- define "marketplace.selector" -}}
app.kubernetes.io/name: {{ . }}
{{- end }}

{{/*
Init containers that block until every "host:port" in the list accepts TCP. A Service only routes to
ready pods, so an open port means the dependency is healthy. Usage:
  {{ include "marketplace.waitFor" (list "postgres:5432" "kafka:9092") | nindent 6 }}
*/}}
{{- define "marketplace.waitFor" -}}
initContainers:
{{- range $i, $target := . }}
{{- $parts := splitList ":" $target }}
  - name: wait-{{ $i }}-{{ index $parts 0 }}
    image: busybox:1.37
    command:
      - sh
      - -c
      - until nc -z -w 2 {{ index $parts 0 }} {{ index $parts 1 }}; do sleep 2; done
{{- end }}
{{- end }}
