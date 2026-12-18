name: Check domain imports (${forbidden})
on: [pull_request]
permissions:
  contents: read
jobs:
  boundary:
    runs-on: ubuntu-latest
    timeout-minutes: 5
    steps:
      - uses: actions/checkout@v4
        with:
          path: candidate
          persist-credentials: false
      - uses: actions/checkout@v4
        with:
          ref: <#noparse>${{ github.event.pull_request.base.sha }}</#noparse>
          path: policy
          persist-credentials: false
      - name: Check candidate with base policy
        working-directory: candidate
        run: python3 -I ../policy/tools/check_boundary.py
