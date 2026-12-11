{# towncrier's template for a release's CHANGELOG.md section (pyproject.toml): each type's heading alone on its line,
   then one "- " line per fragment, as CHANGELOG.md's sections read. The fragments' names are not printed. #}
{% for section, _ in sections.items() %}
{% for category, val in definitions.items() if category in sections[section] %}

{{ definitions[category]['name'] }}
{% for text, values in sections[section][category].items() %}
- {{ text }}
{% endfor %}
{% endfor %}
{% endfor %}


