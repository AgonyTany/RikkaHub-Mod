args => {
    if (!args || typeof args.input !== "string" || args.input.length > 4096) {
        throw new Error("Expected input text of at most 4096 UTF-16 code units");
    }
    return args.input
        .split(/\r\n|\n|\r/u)
        .map(line => line.trim())
        .filter(line => line.length > 0)
        .map((line, index) => `${index + 1}. ${line}`)
        .join("\n");
}
