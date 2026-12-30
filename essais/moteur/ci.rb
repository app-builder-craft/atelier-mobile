require 'open3'
require 'tmpdir'
require 'yaml'

jobs = YAML.safe_load(File.read(ARGV.fetch(0)), aliases: true).fetch('jobs')
verify = jobs.fetch('verify')
obligatoires = jobs.keys - ['verify']
raise 'Tâches attendues' unless (%w[coque moteur android dessiner] - obligatoires).empty?
raise 'Tâches parallèles attendues' unless obligatoires.all? { |nom| !jobs.fetch(nom).key?('needs') }
duree_essais = obligatoires.map { |nom| jobs.fetch(nom).fetch('timeout-minutes') }.max
raise 'Vingt minutes pour les essais et verify' if duree_essais + verify.fetch('timeout-minutes') > 20
raise 'Tâche verify obligatoire' unless verify.fetch('name') == 'verify' &&
  verify.fetch('needs').sort == obligatoires.sort && verify.fetch('if') == '${{ always() }}'
etape = verify.fetch('steps').last
env = etape.fetch('env')
obligatoires.each { |nom| raise "Résultat #{nom} ignoré" unless env[nom.upcase] == "${{ needs.#{nom}.result }}" }
script = etape.fetch('run')
verts = env.transform_values { 'success' }
raise 'Tous les contrôles réussissent' unless system(verts, 'bash', '-e', '-c', script, out: File::NULL)

def detecte(script, verts)
  verts.keys.all? do |nom|
    %w[failure cancelled skipped].all? do |statut|
      !system(verts.merge(nom => statut), 'bash', '-e', '-c', script, out: File::NULL)
    end
  end
end

raise 'Un résultat non réussi passe' unless detecte(script, verts)
verts.each_key do |nom|
  sabotage = script.sub(%Q("$#{nom}" == success), 'true')
  raise "Sabotage #{nom} non détecté" if detecte(sabotage, verts)
end

etape_android = jobs.fetch('android').fetch('steps').last.fetch('run')
Dir.mktmpdir do |repertoire|
  Dir.chdir(repertoire) do
    Dir.mkdir('essais')
    Dir.mkdir('essais/android')
    File.write('essais/android/verifier', "#!/usr/bin/env bash\ntest \"\$M3B_COMPILER_SEUL\" == 1\n")
    File.chmod(0o755, 'essais/android/verifier')
    fichiers = { 'ANDROID_HOME' => repertoire, 'GITHUB_STEP_SUMMARY' => 'resume' }
    controle = lambda do |source|
      sortie, statut = Open3.capture2e(fichiers, 'bash', '-eo', 'pipefail', '-c', source)
      statut.success? && File.exist?('resume') && File.read('resume') == sortie &&
        sortie.include?('Parcours sur appareil sauté.')
    end
    raise 'Émulateur absent sans mention' unless controle.call(etape_android)
    File.delete('resume')
    sabotage = etape_android.sub('tee -a "$GITHUB_STEP_SUMMARY"', 'cat')
    raise 'Sabotage du résumé non détecté' if controle.call(sabotage)
  end
end
puts 'VERT verify et émulateur absent, sabotages détectés'
